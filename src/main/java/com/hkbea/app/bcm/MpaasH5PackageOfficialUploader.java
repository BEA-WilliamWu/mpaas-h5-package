package com.hkbea.app.bcm;

import com.aliyun.mpaas20201028.Client;
import com.aliyun.mpaas20201028.models.*;
import com.aliyun.teaopenapi.models.Config;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.http.HttpEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.mime.MultipartEntityBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.text.SimpleDateFormat;

/**
 * 最终版：
 * 1. 彻底修复 ListMcubeNebulaResourcesResponse 出参解析（手动 JSON 解析，绕过 SDK 实体类）
 * 2. 100% 匹配官方 JSON 返回格式提取 h5Version
 * 3. 自动版本号生成 + 自定义发布类型
 */
public class MpaasH5PackageOfficialUploader {
    private static final Logger logger = LoggerFactory.getLogger(MpaasH5PackageOfficialUploader.class);
    // 四段式版本号正则（匹配 x.x.x.x 格式）
    private static final Pattern VERSION_PATTERN = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$");

    // ========== 基础配置 ==========
    private final String accessKeyId;
    private final String accessKeySecret;
    private final String endpoint;
    private final String appId;
    private final String tenantId;
    private final String workspaceId;

    // ========== 离线包上传配置 ==========
    private final String packagePath;
    private final String h5Id;
    private String h5Version; // 支持auto自动生成
    private final String h5Name;
    private final String mainUrl;
    private final String vhost;
    private final Integer autoInstall;
    private final Integer resourceType;
    private final Integer installType;
    private final String platform;
    private final String clientVersionMin;
    private final String clientVersionMax;
    private final Integer repeatNebula;

    // ========== 发布任务配置 ==========
    private final Integer publishType;
    private final Integer publishMode;
    private final String memo;
    private final Long id;
    private final String greyEndtimeData;
    private final Integer greyNum;
    private final String whitelistIds;

    /**
     * 构造函数（自动版本号逻辑）
     */
    public MpaasH5PackageOfficialUploader(
            String accessKeyId, String accessKeySecret, String endpoint,
            String appId, String tenantId, String workspaceId, String packagePath,
            String h5Id, String h5Name, String h5Version, String mainUrl, String vhost,
            Integer autoInstall, Integer resourceType, Integer installType,
            String platform, String clientVersionMin, String clientVersionMax, Integer repeatNebula,
            Integer publishType, Integer publishMode, String greyEndtimeData, Integer greyNum, String whitelistIds) throws Exception {

        // 基础配置
        this.accessKeyId = accessKeyId;
        this.accessKeySecret = accessKeySecret;
        this.endpoint = endpoint;
        this.appId = appId;
        this.tenantId = tenantId;
        this.workspaceId = workspaceId == null ? "default" : workspaceId;

        // 离线包上传配置
        this.packagePath = packagePath;
        this.h5Id = h5Id;
        this.h5Name = h5Name;
        this.mainUrl = mainUrl;
        this.vhost = vhost;
        this.autoInstall = autoInstall;
        this.resourceType = resourceType;
        this.installType = installType;
        this.platform = platform;
        this.clientVersionMin = clientVersionMin;
        this.clientVersionMax = clientVersionMax;
        this.repeatNebula = repeatNebula;

        // 自动版本号逻辑
        if ("auto".equalsIgnoreCase(h5Version)) {
            logger.info("h5Version=auto，开始自动生成版本号...");
            String latestVersion = getLatestH5Version();
            logger.info("查询到 {} 最新版本号：{}", h5Id, latestVersion);
            this.h5Version = incrementVersion(latestVersion);
            logger.info("自动生成新版本号：{}", this.h5Version);
        } else {
            this.h5Version = h5Version;
            logger.info("使用手动指定的版本号：{}", this.h5Version);
        }

        // 发布任务配置
        this.publishType = publishType == null ? 3 : publishType;
        this.publishMode = publishMode;
        this.id = 0L;
        this.memo = "自动发布任务 - " + this.h5Version + " - " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        this.greyEndtimeData = greyEndtimeData;
        this.greyNum = greyNum;
        this.whitelistIds = whitelistIds;
    }

    /**
     * 初始化 mPaaS Client
     */
    private Client initMpaasClient() throws Exception {
        Config config = new Config()
                .setAccessKeyId(accessKeyId)
                .setAccessKeySecret(accessKeySecret)
                .setEndpoint(endpoint);
        String maskedAccessKey = accessKeyId.substring(0, 6) + "********";
        logger.info("初始化 mPaaS Client：endpoint={}, accessKeyId={}", endpoint, maskedAccessKey);
        return new Client(config);
    }

    /**
     * 核心：修复版 - 手动解析 JSON 获取最新版本号（100% 匹配官方返回格式）
     */
    private String getLatestH5Version() throws Exception {
        logger.info("【自动版本号】查询 {} 的所有离线包版本（手动解析官方 JSON）", h5Id);
        Client client = initMpaasClient();

        // 严格按官方文档构建入参
        ListMcubeNebulaResourcesRequest listRequest = new ListMcubeNebulaResourcesRequest()
                .setAppId(appId)
                .setTenantId(tenantId)
                .setWorkspaceId(workspaceId)
                .setH5Id(h5Id)
                .setPageNum(1)
                .setPageSize(10); // 修正：原代码日志写100但参数传10，统一为10

        logger.info("ListMcubeNebulaResourcesRequest 官方参数：");
        logger.info("  - appId={}, tenantId={}, workspaceId={}", appId, tenantId, workspaceId);
        logger.info("  - h5Id={}, pageNum={}, pageSize={}", h5Id, 1, 10);

        // 执行查询并获取完整响应
        ListMcubeNebulaResourcesResponse listResponse = client.listMcubeNebulaResources(listRequest);
        String responseJson = JSON.toJSONString(listResponse);
        logger.info("ListMcubeNebulaResourcesResponse 原始 JSON：{}", responseJson);

        // ========== 手动解析 JSON（修复路径和字段名错误） ==========
        List<String> versionList = new ArrayList<>();
        try {
            // 1. 解析顶层 JSON
            JSONObject rootObj = JSON.parseObject(responseJson);

            // 2. 先获取 body 节点（关键修复：官方返回的resultCode在body下）
            JSONObject bodyObj = rootObj.getJSONObject("body");
            if (bodyObj == null) {
                logger.warn("未找到 body 节点，尝试兼容顶层解析");
                bodyObj = rootObj; // 兼容处理：防止部分环境返回格式不同
            }

            // 3. 从body节点检查 resultCode 是否为 OK
            String resultCode = bodyObj.getString("resultCode");
            logger.info("获取到 resultCode：{}", resultCode);
            if (resultCode == null || !"OK".equals(resultCode)) {
                throw new RuntimeException("查询失败：resultCode=" + resultCode);
            }

            // 4. 从body节点获取 listMcubeNebulaResourceResult 节点
            JSONObject resultObj = bodyObj.getJSONObject("listMcubeNebulaResourceResult");
            if (resultObj == null) {
                logger.warn("未找到 listMcubeNebulaResourceResult 节点");
                return "1.0.0.0";
            }

            // 5. 检查查询是否成功
            boolean isSuccess = resultObj.getBooleanValue("success");
            if (!isSuccess) {
                String resultMsg = resultObj.getString("resultMsg");
                throw new RuntimeException("查询离线包列表失败：" + (resultMsg == null ? "无错误信息" : resultMsg));
            }

            // 6. 获取 nebulaResourceInfo 数组（关键修复：字段名是单数而非复数）
            JSONArray resourceArray = resultObj.getJSONArray("nebulaResourceInfo");
            // 兼容处理：同时支持单数和复数字段名
            if (resourceArray == null || resourceArray.isEmpty()) {
                resourceArray = resultObj.getJSONArray("nebulaResourceInfos");
                logger.info("未找到 nebulaResourceInfo 数组，尝试 nebulaResourceInfos 数组：{}",
                        resourceArray == null ? "空" : resourceArray.size());
            }

            if (resourceArray == null || resourceArray.isEmpty()) {
                logger.warn("离线包版本数组为空，无历史版本");
                return "1.0.0.0";
            }

            // 7. 遍历数组提取 h5Version
            logger.info("开始解析版本数组，共 {} 条数据", resourceArray.size());
            for (int i = 0; i < resourceArray.size(); i++) {
                JSONObject resourceObj = resourceArray.getJSONObject(i);
                if (resourceObj == null) {
                    logger.warn("第 {} 条数据为空，跳过", i+1);
                    continue;
                }

                // 提取 h5Version 字段（严格匹配官方字段名）
                String h5Version = resourceObj.getString("h5Version");
                if (h5Version == null || h5Version.isEmpty()) {
                    logger.warn("第 {} 条数据无 h5Version 字段，跳过", i+1);
                    continue;
                }

                // 校验版本号格式
                if (VERSION_PATTERN.matcher(h5Version).matches()) {
                    versionList.add(h5Version);
                    logger.info("第 {} 条数据 - 有效版本号：{}", i+1, h5Version);
                } else {
                    logger.warn("第 {} 条数据 - 版本号格式错误（非 x.x.x.x）：{}，跳过", i+1, h5Version);
                }
            }
        } catch (Exception e) {
            logger.error("解析 JSON 失败", e);
            throw new RuntimeException("解析离线包列表 JSON 失败：" + e.getMessage(), e);
        }

        // 无有效版本号时默认从 1.0.0.0 开始
        if (versionList.isEmpty()) {
            logger.warn("未查询到 {} 的有效历史版本，默认使用初始版本 1.0.0.0", h5Id);
            return "1.0.0.0";
        }

        // 找到最大版本号
        String latestVersion = versionList.get(0);
        for (String version : versionList) {
            if (compareVersion(version, latestVersion) > 0) {
                latestVersion = version;
            }
        }
        logger.info("【自动版本号】查询到 {} 最新版本号：{}", h5Id, latestVersion);
        return latestVersion;
    }

    /**
     * 版本号比较（四段式）
     */
    private int compareVersion(String version1, String version2) {
        Matcher m1 = VERSION_PATTERN.matcher(version1);
        Matcher m2 = VERSION_PATTERN.matcher(version2);
        if (!m1.matches() || !m2.matches()) {
            throw new IllegalArgumentException("版本号格式错误，必须是 x.x.x.x：" + version1 + "/" + version2);
        }

        int v1_1 = Integer.parseInt(m1.group(1));
        int v1_2 = Integer.parseInt(m1.group(2));
        int v1_3 = Integer.parseInt(m1.group(3));
        int v1_4 = Integer.parseInt(m1.group(4));

        int v2_1 = Integer.parseInt(m2.group(1));
        int v2_2 = Integer.parseInt(m2.group(2));
        int v2_3 = Integer.parseInt(m2.group(3));
        int v2_4 = Integer.parseInt(m2.group(4));

        if (v1_1 != v2_1) return Integer.compare(v1_1, v2_1);
        if (v1_2 != v2_2) return Integer.compare(v1_2, v2_2);
        if (v1_3 != v2_3) return Integer.compare(v1_3, v2_3);
        return Integer.compare(v1_4, v2_4);
    }

    /**
     * 版本号自增（仅最后一位+1）
     */
    private String incrementVersion(String version) {
        Matcher matcher = VERSION_PATTERN.matcher(version);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("版本号格式错误，必须是 x.x.x.x：" + version);
        }

        int seg1 = Integer.parseInt(matcher.group(1));
        int seg2 = Integer.parseInt(matcher.group(2));
        int seg3 = Integer.parseInt(matcher.group(3));
        int seg4 = Integer.parseInt(matcher.group(4)) + 1; // 最后一位+1

        return String.format("%d.%d.%d.%d", seg1, seg2, seg3, seg4);
    }

    /**
     * 步骤1：获取 OSS 上传 Token
     */
    private GetMcubeFileTokenResponseBody.GetMcubeFileTokenResponseBodyGetFileTokenResultFileToken getOssUploadToken() throws Exception {
        logger.info("【步骤1】获取 OSS 上传 Token...");
        Client client = initMpaasClient();

        GetMcubeFileTokenRequest tokenRequest = new GetMcubeFileTokenRequest()
                .setAppId(appId)
                .setTenantId(tenantId)
                .setWorkspaceId(workspaceId)
                .setOnexFlag(true);

        GetMcubeFileTokenResponse tokenResponse = client.getMcubeFileToken(tokenRequest);
        logger.info("GetMcubeFileTokenResponse：{}", JSON.toJSONString(tokenResponse));

        GetMcubeFileTokenResponseBody responseBody = tokenResponse.getBody();
        if (responseBody == null || !"OK".equals(responseBody.getResultCode())) {
            throw new RuntimeException("获取 OSS Token 失败：" + (responseBody == null ? "响应为空" : responseBody.getResultMessage()));
        }

        if (responseBody.getGetFileTokenResult() == null || responseBody.getGetFileTokenResult().getFileToken() == null) {
            throw new RuntimeException("获取 OSS Token 失败：无 FileToken 信息");
        }

        logger.info("✅ 获取 OSS Token 成功！");
        return responseBody.getGetFileTokenResult().getFileToken();
    }

    /**
     * 步骤2：上传离线包到 OSS
     */
    private String uploadPackageToOss(GetMcubeFileTokenResponseBody.GetMcubeFileTokenResponseBodyGetFileTokenResultFileToken fileToken) throws Exception {
        logger.info("【步骤2】上传离线包到 OSS：{}", packagePath);
        File packageFile = new File(packagePath);
        if (!packageFile.exists() || !packageFile.isFile()) {
            throw new RuntimeException("离线包不存在：" + packagePath);
        }

        String host = fileToken.getHost();
        String accessId = fileToken.getAccessid();
        String policy = fileToken.getPolicy();
        String signature = fileToken.getSignature();
        String dir = fileToken.getDir();
        String ossKey = dir + "/" + packageFile.getName();
        String fileUrl = host + "/" + ossKey;

        try (CloseableHttpClient httpClient = HttpClients.createDefault()) {
            HttpPost httpPost = new HttpPost(host);
            MultipartEntityBuilder builder = MultipartEntityBuilder.create();
            builder.addTextBody("key", ossKey, ContentType.TEXT_PLAIN);
            builder.addTextBody("OSSAccessKeyId", accessId, ContentType.TEXT_PLAIN);
            builder.addTextBody("policy", policy, ContentType.TEXT_PLAIN);
            builder.addTextBody("signature", signature, ContentType.TEXT_PLAIN);
            builder.addTextBody("success_action_status", "200", ContentType.TEXT_PLAIN);
            builder.addBinaryBody("file", new FileInputStream(packageFile), ContentType.DEFAULT_BINARY, packageFile.getName());

            HttpEntity entity = builder.build();
            httpPost.setEntity(entity);

            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                int statusCode = response.getStatusLine().getStatusCode();
                if (statusCode != 200) {
                    throw new RuntimeException("OSS 上传失败，状态码：" + statusCode + "，响应：" + EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8));
                }
                logger.info("✅ OSS 上传成功，fileUrl：{}", fileUrl);
                return fileUrl;
            }
        }
    }

    /**
     * 步骤3：上传离线资源包（使用自动生成的版本号）
     */
    private Long uploadNebulaResource(String fileUrl) throws Exception {
        logger.info("【步骤3】上传离线资源包（版本号：{}）...", h5Version);
        Client client = initMpaasClient();

        CreateMcubeNebulaResourceRequest resourceRequest = new CreateMcubeNebulaResourceRequest()
                .setAppId(appId)
                .setTenantId(tenantId)
                .setWorkspaceId(workspaceId)
                .setOnexFlag(true)
                .setH5Id(h5Id)
                .setH5Name(h5Name)
                .setH5Version(h5Version)
                .setMainUrl(mainUrl)
                .setVhost(vhost)
                .setAutoInstall(autoInstall)
                .setResourceType(resourceType)
                .setInstallType(installType)
                .setPlatform(platform)
                .setClientVersionMin(clientVersionMin)
                .setClientVersionMax(clientVersionMax)
                .setFileUrl(fileUrl)
                .setRepeatNebula(repeatNebula);

        CreateMcubeNebulaResourceResponse resourceResponse = client.createMcubeNebulaResource(resourceRequest);
        logger.info("CreateMcubeNebulaResourceResponse：{}", JSON.toJSONString(resourceResponse));

        CreateMcubeNebulaResourceResponseBody responseBody = resourceResponse.getBody();
        if (responseBody == null) {
            throw new RuntimeException("上传离线包失败：响应体为空");
        }

        CreateMcubeNebulaResourceResponseBody.CreateMcubeNebulaResourceResponseBodyCreateMcubeNebulaResourceReslult resultObj =
                responseBody.getCreateMcubeNebulaResourceReslult();

        if (resultObj == null || !Boolean.TRUE.equals(resultObj.getSuccess())) {
            throw new RuntimeException("上传离线包失败：" + (resultObj == null ? "无结果" : resultObj.getResultMsg()));
        }

        String resourceIdStr = resultObj.getNebulaResourceId();
        if (resourceIdStr == null || resourceIdStr.isEmpty()) {
            throw new RuntimeException("上传成功但未返回 packageId");
        }

        Long packageId = Long.parseLong(resourceIdStr);
        logger.info("✅ 离线资源包上传成功！packageId：{}，版本号：{}", packageId, h5Version);
        return packageId;
    }

    /**
     * 步骤4：创建离线包发布任务
     */
    private void createNebulaReleaseTask(Long packageId) throws Exception {
        logger.info("【步骤4】创建离线包发布任务（版本号：{}）...", h5Version);
        if (packageId == null) {
            throw new RuntimeException("创建发布任务失败：packageId 为空");
        }
        Client client = initMpaasClient();

        CreateMcubeNebulaTaskRequest taskRequest = new CreateMcubeNebulaTaskRequest()
                .setAppId(appId)
                .setTenantId(tenantId)
                .setWorkspaceId(workspaceId)
                .setPublishType(publishType)
                .setId(id)
                .setPackageId(packageId)
                .setMemo(memo);

        if (publishType == 2) {
            if (publishMode == null) {
                throw new RuntimeException("灰度发布必须配置 publishMode 参数");
            }
            taskRequest.setPublishMode(publishMode);

            if (publishMode == 2) {
                if (greyEndtimeData == null || greyNum == null) {
                    throw new RuntimeException("时间窗灰度必须配置 greyEndtimeData 和 greyNum");
                }
                taskRequest.setGreyEndtimeData(greyEndtimeData)
                        .setGreyNum(greyNum);
            }

            if (publishMode == 1 && whitelistIds != null && !whitelistIds.isEmpty()) {
                taskRequest.setWhitelistIds(whitelistIds);
            }
        }

        CreateMcubeNebulaTaskResponse taskResponse = client.createMcubeNebulaTask(taskRequest);
        logger.info("CreateMcubeNebulaTaskResponse：{}", JSON.toJSONString(taskResponse));

        CreateMcubeNebulaTaskResponseBody responseBody = taskResponse.getBody();
        if (responseBody == null) {
            throw new RuntimeException("创建发布任务失败：响应体为空");
        }

        CreateMcubeNebulaTaskResponseBody.CreateMcubeNebulaTaskResponseBodyCreateMcubeNebulaTaskResult resultObj =
                responseBody.getCreateMcubeNebulaTaskResult();

        if (resultObj == null || !Boolean.TRUE.equals(resultObj.getSuccess())) {
            throw new RuntimeException("创建发布任务失败：" + (resultObj == null ? "无结果" : resultObj.getResultMsg()));
        }

        logger.info("✅ 发布任务创建成功！nebulaTaskId：{}，版本号：{}", resultObj.getNebulaTaskId(), h5Version);
    }

    /**
     * 核心执行流程
     */
    public void execute() {
        try {
            logger.info("========== 开始执行 H5 离线包上传+发布流程（版本号：{}）==========", h5Version);

            GetMcubeFileTokenResponseBody.GetMcubeFileTokenResponseBodyGetFileTokenResultFileToken fileToken = getOssUploadToken();
            String fileUrl = uploadPackageToOss(fileToken);
            Long packageId = uploadNebulaResource(fileUrl);
            createNebulaReleaseTask(packageId);

            logger.info("========== H5 离线包上传+发布流程执行完成（版本号：{}）==========", h5Version);
        } catch (Exception e) {
            logger.error("流程执行失败", e);
            throw new RuntimeException("全流程执行失败", e);
        }
    }

    /**
     * 主函数（支持h5Version=auto）
     */
    public static void main(String[] args) {
        logger.info("========== 程序启动，参数总数：{} ==========", args.length);

        if (args.length < 23) {
            logger.error("参数错误！请传入 23 个参数：");
            logger.error("1-19：基础参数（accessKeyId, accessKeySecret, endpoint, appId, tenantId, workspaceId, packagePath, h5Id, h5Name, h5Version（auto=自动生成）, mainUrl, vhost, autoInstall, resourceType, installType, platform, clientVersionMin, clientVersionMax, repeatNebula）");
            logger.error("20：publishType（2=灰度，3=正式）");
            logger.error("21：publishMode（灰度模式：1=白名单/2=时间窗/4=全量，正式发布填null）");
            logger.error("22：greyEndtimeData（时间窗结束时间，格式YYYY-MM-dd HH:mm:ss，非时间窗填null）");
            logger.error("23：greyNum（时间窗灰度人数，非时间窗填null）");
            System.exit(1);
        }

        // 解析参数
        String accessKeyId = args[0];
        String accessKeySecret = args[1];
        String endpoint = args[2];
        String appId = args[3];
        String tenantId = args[4];
        String workspaceId = args[5];
        String packagePath = args[6];
        String h5Id = args[7];
        String h5Name = args[8];
        String h5Version = args[9]; // 支持auto
        String mainUrl = args[10];
        String vhost = args[11];
        Integer autoInstall = Integer.parseInt(args[12]);
        Integer resourceType = Integer.parseInt(args[13]);
        Integer installType = Integer.parseInt(args[14]);
        String platform = args[15];
        String clientVersionMin = args[16];
        String clientVersionMax = args[17];
        Integer repeatNebula = Integer.parseInt(args[18]);

        Integer publishType = "null".equals(args[19]) ? null : Integer.parseInt(args[19]);
        Integer publishMode = "null".equals(args[20]) ? null : Integer.parseInt(args[20]);
        String greyEndtimeData = "null".equals(args[21]) ? null : args[21];
        Integer greyNum = "null".equals(args[22]) ? null : Integer.parseInt(args[22]);
        String whitelistIds = null;

        // 打印参数汇总
        logger.info("===== 入参汇总 =====");
        logger.info("基础参数：appId={}, h5Id={}, h5Version={}, packagePath={}", appId, h5Id, h5Version, packagePath);
        logger.info("发布参数：publishType={}({})", publishType, publishType == 2 ? "灰度" : "正式");

        try {
            MpaasH5PackageOfficialUploader uploader = new MpaasH5PackageOfficialUploader(
                    accessKeyId, accessKeySecret, endpoint,
                    appId, tenantId, workspaceId, packagePath,
                    h5Id, h5Name, h5Version, mainUrl, vhost,
                    autoInstall, resourceType, installType,
                    platform, clientVersionMin, clientVersionMax, repeatNebula,
                    publishType, publishMode, greyEndtimeData, greyNum, whitelistIds
            );
            uploader.execute();
        } catch (Exception e) {
            logger.error("程序初始化失败", e);
            System.exit(1);
        }

        System.exit(0);
    }
}