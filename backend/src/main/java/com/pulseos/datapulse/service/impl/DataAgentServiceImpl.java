package com.pulseos.datapulse.service.impl;

import com.pulseos.datapulse.ai.DataPulseAiTools;
import com.pulseos.datapulse.common.BusinessException;
import com.pulseos.datapulse.config.UserContext;
import com.pulseos.datapulse.dto.AgentQueryResultVO;
import com.pulseos.datapulse.dto.AskAgentRequest;
import com.pulseos.datapulse.entity.QueryHistory;
import com.pulseos.datapulse.entity.SysDatasource;
import com.pulseos.datapulse.entity.SysSqlExample;
import com.pulseos.datapulse.mapper.QueryHistoryMapper;
import com.pulseos.datapulse.service.DataAgentService;
import com.pulseos.datapulse.service.DynamicDataSourceService;
import com.pulseos.datapulse.service.SchemaCatalogService;
import com.pulseos.datapulse.service.SemanticQueryCacheService;
import com.pulseos.datapulse.service.SqlExampleRetrievalService;
import com.pulseos.datapulse.service.SqlSafetySandboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 【DataPulse 核心 Text-to-SQL 智能取数编排服务】
 *
 * 通俗理解：这是用户提问“谁是最大的客户 / 统计各大区销售额”后的总控流水线（历史类名沿用 DataAgentServiceImpl，本质是严谨的 Text-to-SQL 取数管线）：
 * 1. 先查 Redis 语义缓存：相同或同义问题毫秒级直出，省大模型 Token 和数据库算力；
 * 2. 拼装当前数据源白名单 Schema 字典 + 相似 Few-Shot SQL 示例，交给 DeepSeek 推导标准 SQL（自动区分 MySQL / PostgreSQL 方言）；
 * 3. 送进 JSqlParser AST 安全沙箱：拦截一切写操作/敏感系统表，并自动注入 LIMIT 兜底；
 * 4. 若执行报字段/语法错，允许把报错回喂给模型自动自愈修正一次；
 * 5. 把最终查询结果与自动推荐图表类型封装返回，同时异步落库审计日志并回写语义缓存。
 */
@Service
public class DataAgentServiceImpl implements DataAgentService {

    private static final Logger log = LoggerFactory.getLogger(DataAgentServiceImpl.class);

    private final SchemaCatalogService schemaCatalogService;
    private final SqlSafetySandboxService sqlSafetySandboxService;
    private final DynamicDataSourceService dynamicDataSourceService;
    private final SemanticQueryCacheService semanticQueryCacheService;
    private final SqlExampleRetrievalService sqlExampleRetrievalService;
    private final QueryHistoryMapper queryHistoryMapper;
    private final DataPulseAiTools dataPulseAiTools;
    private final ObjectProvider<ChatClient> statelessChatClientProvider;
    private final ObjectProvider<ChatClient> conversationalChatClientProvider;
    private final ObjectProvider<ChatMemory> chatMemoryProvider;

    @Value("${spring.ai.openai.api-key:}")
    private String llmApiKey;

    public DataAgentServiceImpl(
            SchemaCatalogService schemaCatalogService,
            SqlSafetySandboxService sqlSafetySandboxService,
            DynamicDataSourceService dynamicDataSourceService,
            SemanticQueryCacheService semanticQueryCacheService,
            SqlExampleRetrievalService sqlExampleRetrievalService,
            QueryHistoryMapper queryHistoryMapper,
            DataPulseAiTools dataPulseAiTools,
            @Qualifier("statelessChatClient") ObjectProvider<ChatClient> statelessChatClientProvider,
            @Qualifier("conversationalChatClient") ObjectProvider<ChatClient> conversationalChatClientProvider,
            ObjectProvider<ChatMemory> chatMemoryProvider) {
        this.schemaCatalogService = schemaCatalogService;
        this.sqlSafetySandboxService = sqlSafetySandboxService;
        this.dynamicDataSourceService = dynamicDataSourceService;
        this.semanticQueryCacheService = semanticQueryCacheService;
        this.sqlExampleRetrievalService = sqlExampleRetrievalService;
        this.queryHistoryMapper = queryHistoryMapper;
        this.dataPulseAiTools = dataPulseAiTools;
        this.statelessChatClientProvider = statelessChatClientProvider;
        this.conversationalChatClientProvider = conversationalChatClientProvider;
        this.chatMemoryProvider = chatMemoryProvider;
    }

    private boolean isLlmConfigured() {
        return llmApiKey != null
                && !llmApiKey.isBlank()
                && !llmApiKey.startsWith("sk-placeholder")
                && statelessChatClientProvider.getIfAvailable() != null;
    }

    @Override
    public AgentQueryResultVO askAgent(AskAgentRequest request) {
        Long userId = UserContext.getCurrentUserId();
        String userPrompt = request.getPrompt() != null ? request.getPrompt().trim() : "";
        String customSql = request.getCustomSql() != null ? request.getCustomSql().trim() : "";

        if (userPrompt.isEmpty() && customSql.isEmpty()) {
            throw new BusinessException(400, "提问需求或自定义 SQL 不能为空");
        }

        Long datasourceId = request.getDatasourceId() != null ? request.getDatasourceId() : 1L;
        SysDatasource ds = dynamicDataSourceService.getById(datasourceId);
        Set<String> allowedTables = schemaCatalogService.getWhitelistedTables(ds.getId());

        String generatedSql;
        boolean isCustomSqlMode = !customSql.isEmpty();
        List<String> fewShotQuestions = List.of();

        if (isCustomSqlMode) {
            generatedSql = customSql;
            if (userPrompt.isEmpty()) {
                userPrompt = "自定义 SQL 执行分析";
            }
        } else {
            // 0. 快速识别纯寒暄/日常闲聊（排除包含删库/改表/敏感表意图的危险指令），直接返回友好引导卡片，不误报安全拦截也不污染审计台账
            if (!hasMaliciousSqlIntent(userPrompt) && isObviousChitchat(userPrompt)) {
                return buildChitchatGuidanceResult(ds, userPrompt, null, allowedTables);
            }

            // 1. 尝试从 Redis 查询指纹缓存中读取 (命中则毫秒级返回)
            AgentQueryResultVO cached = semanticQueryCacheService.get(ds.getId(), userPrompt);
            if (cached != null) {
                cached.setCacheHit(true);
                cached.setDatasourceId(ds.getId());
                cached.setDatasourceName(ds.getName());
                if (cached.getResponseType() == null || cached.getResponseType().isBlank()) {
                    cached.setResponseType(Integer.valueOf(1).equals(cached.getIsSafe()) ? "SQL_RESULT" : "SECURITY_BLOCK");
                }
                return cached;
            }

            // 2. 动态获取当前数据源已授权的数仓元数据 DDL 字典与白名单
            String schemaContext = schemaCatalogService.getWarehouseSchemaPrompt(ds.getId());

            // 2.5 Few-Shot 相似问题与 SQL 示例向量检索（异常时降级跳过，不影响主流程）
            String fewShotBlock = "";
            try {
                List<SysSqlExample> matched = sqlExampleRetrievalService.retrieveTopK(ds.getId(), userPrompt, 3);
                if (!matched.isEmpty()) {
                    fewShotQuestions = matched.stream().map(SysSqlExample::getQuestion).toList();
                    StringBuilder fb = new StringBuilder();
                    fb.append("【参考示例（已人工校验的相似问题与 SQL，仅借鉴写法与业务口径，表和字段以元数据字典为准）】\n");
                    for (SysSqlExample ex : matched) {
                        fb.append("Q: ").append(ex.getQuestion()).append("\n");
                        fb.append("SQL: ").append(ex.getSqlText()).append("\n");
                    }
                    fewShotBlock = fb.toString();
                }
            } catch (Exception e) {
                log.warn("[Few-Shot 示例检索异常，跳过注入] error={}", e.getMessage());
            }

            // 3. 调用大模型生成针对性只读 SQL
            generatedSql = generateSqlWithLlm(ds, userPrompt, schemaContext, fewShotBlock);

            // 3.5 若大模型识别为非数仓日常闲聊（返回 NON_DATA_QUERY: 或纯中文回复且无危险指令意图），转为温和友好引导，避免误触红色安全告警
            if (isNonDataGuidanceOutput(generatedSql, userPrompt)) {
                String cleanGuidance = stripGuidancePrefix(generatedSql);
                return buildChitchatGuidanceResult(ds, userPrompt, cleanGuidance, allowedTables);
            }

            // 若用户发出了高危写库/敏感表请求，但大模型出于安全礼貌回复了自然语言而非 SQL，则提取原始危险 SQL 送入 AST 沙箱进行正式拦截与审计留痕
            if (hasMaliciousSqlIntent(userPrompt) && !looksLikeSqlStatement(generatedSql)) {
                String extracted = extractDangerousSqlFromPrompt(userPrompt);
                if (extracted != null) {
                    generatedSql = extracted;
                }
            }
        }

        // 4. 经过 JSqlParser AST 语法树安全审查沙箱（基于动态白名单与方言适配）
        SqlSafetySandboxService.SafetyCheckResult safetyResult =
                sqlSafetySandboxService.inspectAndSanitize(generatedSql, allowedTables, ds.getDbType());

        if (!safetyResult.isSafe()) {
            // 被安全沙箱拦截
            QueryHistory history = QueryHistory.builder()
                    .userId(userId)
                    .userPrompt(userPrompt)
                    .generatedSql(safetyResult.getSanitizedSql())
                    .isSafe(0)
                    .safetyReason(safetyResult.getReason())
                    .executionTimeMs(0L)
                    .rowCount(0)
                    .chartType("table")
                    .insightSummary("【安全风险拦截提示】该查询由于触发安全防御机制已被拒绝执行，未向底层数据库发送任何请求。")
                    .createdAt(LocalDateTime.now())
                    .build();
            queryHistoryMapper.insert(history);

            return AgentQueryResultVO.builder()
                    .historyId(history.getId())
                    .userPrompt(userPrompt)
                    .generatedSql(safetyResult.getSanitizedSql())
                    .isSafe(0)
                    .safetyReason(safetyResult.getReason())
                    .executionTimeMs(0L)
                    .columns(List.of())
                    .rows(List.of())
                    .rowCount(0)
                    .chartType("table")
                    .chartOptions(Map.of())
                    .insightSummary(history.getInsightSummary())
                    .cacheHit(false)
                    .datasourceId(ds.getId())
                    .datasourceName(ds.getName())
                    .fewShotQuestions(fewShotQuestions)
                    .responseType("SECURITY_BLOCK")
                    .suggestedPrompts(buildDatasourceSuggestions(ds, allowedTables))
                    .build();
        }

        // 5. 执行底层只读 SQL 查询 (动态数据源路由)
        JdbcTemplate targetJdbcTemplate = dynamicDataSourceService.getJdbcTemplate(ds.getId());
        long startTime = System.currentTimeMillis();
        List<Map<String, Object>> rows;
        try {
            rows = SchemaCatalogServiceImpl.sanitizeJdbcRows(
                    targetJdbcTemplate.queryForList(safetyResult.getSanitizedSql())
            );
        } catch (Exception e) {
            log.error("[SQL 底层执行失败] sql={}, error={}", safetyResult.getSanitizedSql(), e.getMessage());
            throw new BusinessException(400, "SQL 执行失败: " + e.getMessage());
        }
        long executionTimeMs = System.currentTimeMillis() - startTime;

        List<String> columns = rows.isEmpty() ? List.of() : new ArrayList<>(rows.get(0).keySet());

        // 6. 自动推断最优图表类型并生成 ECharts Options 配置
        String chartType = inferChartType(request.getChartPreference(), columns, rows, userPrompt, safetyResult.getSanitizedSql());
        Map<String, Object> chartOptions = buildEChartsOptions(chartType, columns, rows, userPrompt);

        // 7. 深度商业洞察提炼
        String insightSummary = generateInsightWithLlm(userPrompt, safetyResult.getSanitizedSql(), rows);

        // 8. 持久化记录
        QueryHistory history = QueryHistory.builder()
                .userId(userId)
                .userPrompt(userPrompt)
                .generatedSql(safetyResult.getSanitizedSql())
                .isSafe(1)
                .safetyReason("PASS")
                .executionTimeMs(executionTimeMs)
                .rowCount(rows.size())
                .chartType(chartType)
                .insightSummary(insightSummary)
                .createdAt(LocalDateTime.now())
                .build();
        queryHistoryMapper.insert(history);

        AgentQueryResultVO vo = AgentQueryResultVO.builder()
                .historyId(history.getId())
                .userPrompt(userPrompt)
                .generatedSql(safetyResult.getSanitizedSql())
                .isSafe(1)
                .safetyReason("PASS")
                .executionTimeMs(executionTimeMs)
                .columns(columns)
                .rows(rows)
                .rowCount(rows.size())
                .chartType(chartType)
                .chartOptions(chartOptions)
                .insightSummary(insightSummary)
                .cacheHit(false)
                .datasourceId(ds.getId())
                .datasourceName(ds.getName())
                .fewShotQuestions(fewShotQuestions)
                .responseType("SQL_RESULT")
                .build();

        // 写入 Redis 查询指纹缓存 (TTL: 1小时)
        semanticQueryCacheService.put(ds.getId(), userPrompt, vo, 3600);

        return vo;
    }

    @Override
    public Flux<String> streamChat(AskAgentRequest request) {
        String userPrompt = request != null && request.getPrompt() != null ? request.getPrompt().trim() : "";
        if (userPrompt.isEmpty()) {
            throw new BusinessException(400, "提问内容不能为空");
        }
        Long datasourceId = request.getDatasourceId() != null ? request.getDatasourceId() : 1L;
        String convId = (request.getConversationId() != null && !request.getConversationId().isBlank())
                ? request.getConversationId().trim()
                : "user:" + UserContext.getCurrentUserId() + ":ds:" + datasourceId;

        ChatClient convClient = conversationalChatClientProvider.getIfAvailable();
        if (!isLlmConfigured() || convClient == null) {
            return Flux.just("未配置 DEEPSEEK_API_KEY，请在环境变量中配置后体验 Spring AI 流式多轮对话与 Tool Calling。");
        }

        String agentSystemPrompt = """
                你是 DataPulse 企业级智能数据洞察 Agent（数据源 ID=%d）。
                请结合历史对话上下文，按需调用工具完成分析：
                1. 如需了解表名、字段与业务口径，先调用 listAuthorizedSchema(%d)；
                2. 可调用 searchSimilarSqlExamples(%d, question) 参考历史标准 SQL 写法；
                3. 如需真实查数，必须调用 validateAndExecuteReadOnlySql(%d, sql) 获取经 AST 安全沙箱审查的执行结果；
                4. 严禁臆造数据或跳过安全工具直接输出未验证的数值结论。
                """.formatted(datasourceId, datasourceId, datasourceId, datasourceId);

        return convClient.prompt()
                .system(agentSystemPrompt)
                .user(userPrompt)
                .tools(dataPulseAiTools)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                .stream()
                .content();
    }

    @Override
    public void clearConversationMemory(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        ChatMemory memory = chatMemoryProvider.getIfAvailable();
        if (memory != null) {
            memory.clear(conversationId.trim());
        }
    }

    @Override
    public List<QueryHistory> listHistory(int limit) {
        int safeLimit = Math.min(Math.max(limit, 5), 100);
        return queryHistoryMapper.selectRecentHistoryWithUser(safeLimit);
    }

    @Override
    public QueryHistory getHistoryDetail(Long id) {
        return queryHistoryMapper.selectById(id);
    }

    /**
     * 调用 Spring AI ChatClient 进行 Text-to-SQL 推导
     */
    private String generateSqlWithLlm(SysDatasource ds, String userPrompt, String schemaContext, String fewShotBlock) {
        Long datasourceId = ds.getId();
        boolean isPg = "POSTGRESQL".equalsIgnoreCase(ds.getDbType());
        String dialectLabel = isPg ? "PostgreSQL 16" : "MySQL 8.0";
        String aliasRule = isPg
                ? "3. 列别名必须清晰、具有业务可读性。所有中文别名及在 ORDER BY / GROUP BY 中引用的中文别名，必须一律用英文双引号包裹（例如: \"总对话数\", \"平均耗时\"），严禁使用反引号（`）和 MySQL 专有函数（如 DATE_FORMAT）。"
                : "3. 列别名必须清晰、具有业务可读性。所有中文别名及在 ORDER BY / GROUP BY 中引用的中文别名，必须一律用反引号包裹（例如: `总销售额`, `商品名称`, `销售总数量`）。";

        if (!isLlmConfigured()) {
            if (Long.valueOf(1L).equals(datasourceId)) {
                log.info("[LLM API KEY 未配置，默认数仓使用本地启发式规则兜底]");
                return fallbackSqlHeuristic(userPrompt);
            }
            throw new BusinessException(503, "大模型 API Key 未配置，无法为当前异构数据源自动生成 SQL");
        }
        String systemInstruction = """
            你是企业级智能 Text-to-SQL 数据分析引擎。
            你的职责是基于给出的数据库元数据字典，将用户的自然语言问题转化为精准、严谨、只读的 %s SQL 查询语句。
            
            【必须严格遵守的铁律】：
            1. 只能使用上下文【企业数据库架构元数据字典】中包含的数据表与字段，严禁臆造不存在的表名或字段名。
            2. 严禁任何 DML/DDL（禁止 UPDATE, DELETE, INSERT, DROP, ALTER, TRUNCATE 等任何非只读指令）。
            %s
            4. 排序与条数控制：
               - 当用户明确指定了数量（如“前5个”、“TOP 10”、“前3名”）时，严格按照指定数字使用 LIMIT（如 LIMIT 5）。
               - 当用户明确要求“所有 / 全部 / 列表 / 清单”（例如“查所有商品”、“列出所有订单”）或进行 GROUP BY 汇总分组时，切勿擅自添加 LIMIT 限制！
               - 仅当用户既未指定数量又未要求全部、属于宽泛排行类问题时，才可使用合理的默认上限（例如 LIMIT 50）。
            5. 条件过滤谨慎原则：除非用户问题中有极其明确的状态限制（例如用户明确指出“已支付”、“已完成”），否则切勿擅自主观添加未要求的多余过滤条件（例如不要擅自添加 status IN (...) 等严苛状态码过滤），避免因测试数据或状态流转导致 0 行无数据返回！
            6. 当用户询问客户/用户排行（如“谁是最大的客户”、“消费最多的用户”）且元数据字典中存在跨库宽表视图（如 `v_ticket_sales_customer`、`v_order_customer_detail`、`v_member_profile` 或 `dim_customer`）时，优先查询宽表并直接展示客户真实名称/用户名（`customer_name` / `username`），切勿只输出冰冷的数字 ID！
            7. 若用户输入的是纯寒暄、天气闲聊或与当前数据库分析完全无关的非查数话题（且不包含删除/修改/查询敏感系统表等危险意图），请严格以 `NON_DATA_QUERY:` 开头并用 1~2 句简洁友好的中文引导用户提出针对当前数据源的业务分析问题，严禁输出 SQL。
            8. 正常数据查询时，输出必须只包含一条合法的标准 %s SQL 语句，禁止输出任何寒暄或 Markdown 以外的多余解释。
            """.formatted(dialectLabel, aliasRule, dialectLabel);

        StringBuilder userContentBuilder = new StringBuilder(schemaContext);
        if (fewShotBlock != null && !fewShotBlock.isBlank()) {
            userContentBuilder.append("\n").append(fewShotBlock);
        }
        userContentBuilder.append("\n【用户分析需求】: ").append(userPrompt)
                .append("\n请直接输出标准 ").append(dialectLabel).append(" SQL：");
        String userContent = userContentBuilder.toString();

        try {
            ChatClient chatClient = statelessChatClientProvider.getObject();
            String raw = chatClient.prompt()
                    .system(systemInstruction)
                    .user(userContent)
                    .call()
                    .content();

            if (raw != null && !raw.isBlank()) {
                String cleanSql = raw.replaceAll("(?s)```sql\\s*(.*?)\\s*```", "$1")
                        .replaceAll("(?s)```\\s*(.*?)\\s*```", "$1")
                        .trim();
                if (!cleanSql.isBlank()) {
                    return cleanSql;
                }
            }
        } catch (Exception e) {
            log.warn("[Spring AI Text-to-SQL 调用失败] datasourceId={}, error={}", datasourceId, e.getMessage());
            if (!Long.valueOf(1L).equals(datasourceId)) {
                throw new BusinessException(503, "大模型 SQL 生成服务调用失败，无法为当前异构数据源生成查询，请稍后重试");
            }
        }

        if (!Long.valueOf(1L).equals(datasourceId)) {
            throw new BusinessException(503, "大模型未返回有效 SQL，请调整提问后重试");
        }

        // 仅针对默认星型数仓 (datasourceId=1) 启用离线规则兜底
        return fallbackSqlHeuristic(userPrompt);
    }

    /**
     * 判断数值列是否为非业务指标列（主键/外键 ID、序号、版本号、排序权重、端口号、布尔标志位等），
     * 避免把演出ID、排序权重、端口号等无统计意义的整数画进柱状图。
     */
    static boolean isNonMetricNumericColumn(String colName) {
        if (colName == null || colName.isBlank()) {
            return true;
        }
        String lower = colName.trim().toLowerCase(Locale.ROOT);
        return lower.equals("id")
                || lower.endsWith("_id")
                || lower.endsWith("id")
                || lower.contains("编号")
                || lower.contains("编码")
                || lower.equals("序号")
                || lower.contains("version")
                || lower.contains("版本")
                || lower.contains("sort")
                || lower.contains("排序")
                || lower.equals("port")
                || lower.contains("端口")
                || lower.startsWith("is_")
                || lower.contains("status_code");
    }

    /**
     * 对候选文本列打分，精准挑选最适合作为图表 X 轴的维度列：
     * - 优先选人类可读主名称/标题列（如 演出主标题、客户名称、商品名称）或首列分组维度（如 城市、大区、日期）；
     * - 明确降权编码/单号（如 演出编码 BJ-PHANTOM-2026）与超长副标题/描述列，避免拿编码或正文当 X 轴。
     */
    static String selectBestDimensionColumn(List<String> columns, List<Map<String, Object>> rows) {
        if (columns == null || columns.isEmpty()) {
            return "";
        }
        if (rows == null || rows.isEmpty()) {
            return columns.get(0);
        }

        // 先统计每个非数值文本列的平均字符长度，辅助识别长文本描述列
        Map<String, Double> avgLenMap = new HashMap<>();
        int shortTextColCount = 0;
        for (String col : columns) {
            boolean hasNumber = false;
            boolean hasNonNull = false;
            int totalLen = 0;
            int count = 0;
            for (Map<String, Object> row : rows) {
                Object v = row.get(col);
                if (v != null) {
                    hasNonNull = true;
                    if (v instanceof Number) {
                        hasNumber = true;
                        break;
                    }
                    totalLen += String.valueOf(v).trim().length();
                    count++;
                }
            }
            if (hasNonNull && !hasNumber && count > 0) {
                double avg = (double) totalLen / count;
                avgLenMap.put(col, avg);
                if (avg <= 36.0) {
                    shortTextColCount++;
                }
            }
        }

        String bestCol = null;
        int bestScore = Integer.MIN_VALUE;

        for (int idx = 0; idx < columns.size(); idx++) {
            String col = columns.get(idx);
            if (!avgLenMap.containsKey(col)) {
                continue;
            }
            String lower = col.trim().toLowerCase(Locale.ROOT);
            double avgLen = avgLenMap.get(col);

            int score = 50;
            boolean isLongProseCol = lower.contains("副标题") || lower.contains("描述") || lower.contains("详情")
                    || lower.contains("简介") || lower.contains("备注") || lower.contains("内容")
                    || lower.contains("原因") || lower.contains("规则") || lower.contains("链接")
                    || lower.contains("海报") || lower.contains("头像") || lower.contains("subtitle")
                    || lower.contains("desc") || lower.contains("content") || lower.contains("detail")
                    || lower.contains("remark") || lower.contains("summary") || lower.contains("url")
                    || lower.contains("poster") || lower.contains("avatar") || lower.contains("json");

            boolean isCodeCol = lower.contains("编码") || lower.contains("编号") || lower.contains("单号")
                    || lower.contains("代码") || lower.contains("核验码") || lower.contains("code")
                    || lower.endsWith("_no") || lower.contains("order_no") || lower.contains("trace_id")
                    || lower.contains("thread_id") || lower.contains("key") || lower.contains("hash")
                    || lower.equals("id") || lower.endsWith("_id") || lower.endsWith("id");

            boolean isPrimaryTitleCol = !isLongProseCol && !isCodeCol && (
                    lower.contains("主标题") || lower.contains("标题") || lower.contains("名称")
                            || lower.contains("姓名") || lower.contains("昵称") || lower.contains("客户")
                            || lower.contains("用户名") || lower.contains("商品名") || lower.contains("产品名")
                            || lower.contains("演出名") || lower.contains("部门名")
                            || lower.contains("title") || lower.contains("name")
                            || lower.contains("username") || lower.contains("nickname")
            );

            boolean isGroupingCol = !isLongProseCol && !isCodeCol && (
                    lower.contains("日期") || lower.contains("月份") || lower.contains("年份")
                            || lower.contains("时间") || lower.contains("大区") || lower.contains("城市")
                            || lower.contains("省份") || lower.contains("品类") || lower.contains("分类")
                            || lower.contains("等级") || lower.contains("状态") || lower.contains("渠道")
                            || lower.contains("部门") || lower.contains("场馆") || lower.contains("类型")
                            || lower.contains("角色") || lower.contains("date") || lower.contains("time")
                            || lower.contains("month") || lower.contains("year") || lower.contains("day")
                            || lower.contains("region") || lower.contains("city") || lower.contains("province")
                            || lower.contains("category") || lower.contains("tier") || lower.contains("level")
                            || lower.contains("status") || lower.contains("channel") || lower.contains("dept")
                            || lower.contains("venue") || lower.contains("type") || lower.contains("role")
            );

            if (isLongProseCol) {
                score = -50;
            } else if (isCodeCol) {
                score = 15;
            } else if (isPrimaryTitleCol) {
                score = 110;
            } else if (isGroupingCol) {
                score = 85;
                // 汇总查询（<=5列）中位于第 1 列的分组/时间维度（如 GROUP BY 城市 / 日期 / 状态）优先做 X 轴
                if (idx == 0 && columns.size() <= 5) {
                    score += 30;
                }
            }

            if (avgLen > 36.0 && shortTextColCount > 0) {
                score -= 25;
            }

            if (score > bestScore) {
                bestScore = score;
                bestCol = col;
            }
        }

        return bestCol != null ? bestCol : columns.get(0);
    }

    /**
     * 提取真实可绘图的数值指标列（严格过滤 ID、编码、版本、排序等非指标数字列，绝不把纯文本列硬塞进指标）。
     */
    static List<String> extractMetricColumns(List<String> columns, List<Map<String, Object>> rows, String xCol) {
        if (columns == null || rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<String> metricCols = new ArrayList<>();
        for (String col : columns) {
            if (col.equals(xCol) || isNonMetricNumericColumn(col)) {
                continue;
            }
            boolean hasNumeric = rows.stream().anyMatch(r -> r.get(col) instanceof Number);
            if (hasNumeric) {
                metricCols.add(col);
            }
        }
        return metricCols;
    }

    private enum MetricSemanticGroup {
        AMOUNT,
        COUNT_INDEX,
        RATE_SCORE,
        OTHER
    }

    private static MetricSemanticGroup classifyMetricGroup(String colName, double maxAbs) {
        String lower = colName.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("金额") || lower.contains("销售额") || lower.contains("票房")
                || lower.contains("利润") || lower.contains("毛利") || lower.contains("票价")
                || lower.contains("单价") || lower.contains("成本") || lower.contains("消费")
                || lower.contains("退款") || lower.contains("实付") || lower.contains("总额")
                || lower.contains("客单价") || lower.contains("price") || lower.contains("amount")
                || lower.contains("revenue") || lower.contains("profit") || lower.contains("cost")
                || lower.contains("fee") || lower.contains("gmv")) {
            return MetricSemanticGroup.AMOUNT;
        }
        if (lower.contains("评分") || lower.contains("率") || lower.contains("占比")
                || lower.contains("比例") || lower.contains("折扣") || lower.contains("rating")
                || lower.contains("rate") || lower.contains("ratio") || lower.contains("percent")
                || lower.contains("discount")
                || (lower.contains("score") && maxAbs <= 10.0)) {
            return MetricSemanticGroup.RATE_SCORE;
        }
        if (lower.contains("数量") || lower.contains("人数") || lower.contains("单数")
                || lower.contains("订单量") || lower.contains("笔数") || lower.contains("次数")
                || lower.contains("销量") || lower.contains("座位") || lower.contains("余座")
                || lower.contains("已售") || lower.contains("库存") || lower.contains("分片")
                || lower.contains("热度") || lower.contains("指数") || lower.contains("积分")
                || lower.contains("耗时") || lower.contains("行数") || lower.contains("count")
                || lower.contains("num") || lower.contains("qty") || lower.contains("hot")
                || lower.contains("index") || lower.contains("points") || lower.contains("latency")) {
            return MetricSemanticGroup.COUNT_INDEX;
        }
        return MetricSemanticGroup.OTHER;
    }

    /**
     * 当查询返回 3 个及以上跨量级数值列（例如 观众评分9.8 + 最低票价280 + 最高票价980 + 热度指数9900）时，
     * 挑选最协调的默认绘图指标组合（最多 2 个同量级主指标 + 最多 1 个跨量级副轴指标），防止 3 种以上量级互相压扁。
     */
    static List<String> selectDefaultChartMetrics(List<String> metricCols, Map<String, Double> maxMap) {
        if (metricCols == null || metricCols.size() <= 2) {
            return metricCols == null ? List.of() : new ArrayList<>(metricCols);
        }

        // 先按语义单位分组，并按业务优先级排序：金额/票价 > 数量/热度 > 其他 > 评分/比率
        Map<MetricSemanticGroup, List<String>> grouped = new LinkedHashMap<>();
        for (MetricSemanticGroup g : List.of(
                MetricSemanticGroup.AMOUNT,
                MetricSemanticGroup.COUNT_INDEX,
                MetricSemanticGroup.OTHER,
                MetricSemanticGroup.RATE_SCORE
        )) {
            grouped.put(g, new ArrayList<>());
        }
        for (String col : metricCols) {
            MetricSemanticGroup g = classifyMetricGroup(col, maxMap.getOrDefault(col, 0.0));
            grouped.get(g).add(col);
        }

        // 1. 优先选择成员最多（且同量级相近 < 8 倍）的主指标组，最多取 2 列作为左轴柱状
        List<String> primary = new ArrayList<>();
        MetricSemanticGroup primaryGroup = null;
        for (Map.Entry<MetricSemanticGroup, List<String>> entry : grouped.entrySet()) {
            List<String> cols = entry.getValue();
            if (cols.isEmpty()) continue;
            List<String> coherent = pickScaleCoherentSubset(cols, maxMap, 2);
            if (primary.isEmpty() || (coherent.size() > primary.size() && entry.getKey() != MetricSemanticGroup.RATE_SCORE)) {
                primary = coherent;
                primaryGroup = entry.getKey();
            }
        }

        List<String> selected = new ArrayList<>(primary);
        double primaryMin = selected.stream().mapToDouble(c -> maxMap.getOrDefault(c, 0.0)).filter(v -> v > 0).min().orElse(0.0);
        double primaryMax = selected.stream().mapToDouble(c -> maxMap.getOrDefault(c, 0.0)).max().orElse(0.0);

        // 2. 补充最多 1 个辅助指标（优先不同语义组，既可同量级也可走右轴折线，保证整张图不超过 2 个量级轴）
        for (Map.Entry<MetricSemanticGroup, List<String>> entry : grouped.entrySet()) {
            if (entry.getKey() == primaryGroup || entry.getValue().isEmpty()) {
                continue;
            }
            for (String candidate : entry.getValue()) {
                if (selected.contains(candidate)) continue;
                double candMax = maxMap.getOrDefault(candidate, 0.0);
                // 仅选 1 个辅助指标（保证总系列数 <= 3，且最多只需要左右 2 根 Y 轴）
                if (candMax > 0 || primaryMax == 0) {
                    selected.add(candidate);
                    return selected;
                }
            }
        }

        // 若所有指标在同一语义组但超过 2 列，仅保留同量级前 2 列或再补 1 个跨量级列
        if (selected.size() < 2 && primaryMin >= 0) {
            for (String col : metricCols) {
                if (!selected.contains(col)) {
                    selected.add(col);
                    if (selected.size() >= 2) break;
                }
            }
        }
        return selected;
    }

    private static List<String> pickScaleCoherentSubset(List<String> cols, Map<String, Double> maxMap, int limit) {
        if (cols.size() <= 1) {
            return new ArrayList<>(cols);
        }
        List<String> best = List.of(cols.get(0));
        for (int i = 0; i < cols.size(); i++) {
            double base = maxMap.getOrDefault(cols.get(i), 0.0);
            List<String> bucket = new ArrayList<>();
            bucket.add(cols.get(i));
            for (int j = i + 1; j < cols.size() && bucket.size() < limit; j++) {
                double other = maxMap.getOrDefault(cols.get(j), 0.0);
                if (base <= 0 || other <= 0) {
                    bucket.add(cols.get(j));
                } else {
                    double ratio = Math.max(base, other) / Math.min(base, other);
                    if (ratio < 8.0) {
                        bucket.add(cols.get(j));
                    }
                }
            }
            if (bucket.size() > best.size()) {
                best = bucket;
            }
        }
        return new ArrayList<>(best);
    }

    /**
     * 自动推断最优图表类型 (bar / line / pie / table)：
     * - 无聚合的多属性宽表/实体清单查询（如“查询所有演出”“查询最近10条轨迹”）默认推荐 table（明细数据表）；
     * - 时间维度趋势推荐 line；小样本单指标分类占比推荐 pie；其余汇总排行推荐 bar。
     */
    static String inferChartType(
            String preference,
            List<String> columns,
            List<Map<String, Object>> rows,
            String userPrompt,
            String sanitizedSql
    ) {
        if (preference != null && !preference.isBlank() && !"auto".equalsIgnoreCase(preference)) {
            return preference.toLowerCase(Locale.ROOT);
        }

        if (rows == null || rows.isEmpty() || columns == null || columns.size() < 2) {
            return "table";
        }

        String xCol = selectBestDimensionColumn(columns, rows);
        List<String> metricCols = extractMetricColumns(columns, rows, xCol);
        if (metricCols.isEmpty()) {
            return "table";
        }
        if (rows.size() == 1 && columns.size() >= 5) {
            return "table";
        }

        int textColCount = 0;
        for (String col : columns) {
            boolean hasNumber = rows.stream().anyMatch(r -> r.get(col) instanceof Number);
            boolean hasNonNull = rows.stream().anyMatch(r -> r.get(col) != null);
            if (hasNonNull && !hasNumber) {
                textColCount++;
            }
        }

        String upperSql = sanitizedSql != null ? sanitizedSql.toUpperCase(Locale.ROOT) : "";
        boolean hasAggregation = upperSql.contains("GROUP BY")
                || upperSql.contains("SUM(")
                || upperSql.contains("COUNT(")
                || upperSql.contains("AVG(")
                || upperSql.contains("MAX(")
                || upperSql.contains("MIN(");

        // 实体清单/全表详情查询（无聚合且多文本属性列）：默认进入明细数据表，避免硬画不合理多柱图
        if (!hasAggregation && ((columns.size() >= 6 && textColCount >= 3) || textColCount >= 4)) {
            return "table";
        }

        String dimLower = xCol.toLowerCase(Locale.ROOT);
        // 1. 时间/日期维度趋势推荐折线图
        if (rows.size() >= 2 && (dimLower.contains("date") || dimLower.contains("time")
                || dimLower.contains("日期") || dimLower.contains("月")
                || dimLower.contains("日") || dimLower.contains("年") || dimLower.contains("周"))) {
            return "line";
        }

        // 2. 小样本单指标分类占比适合饼图
        if (rows.size() >= 2 && rows.size() <= 6 && metricCols.size() == 1
                && (dimLower.contains("类") || dimLower.contains("渠道") || dimLower.contains("等级")
                || dimLower.contains("状态") || dimLower.contains("status")
                || dimLower.contains("tier") || dimLower.contains("category"))) {
            return "pie";
        }

        // 3. 多数对比/排行场景首选柱状图
        return "bar";
    }

    /**
     * 自动组装标准化 ECharts 配置项（智能选维度 + 精选不冲突指标 + 多量级自动双 Y 轴柱线组合）
     */
    static Map<String, Object> buildEChartsOptions(String chartType, List<String> columns, List<Map<String, Object>> rows, String title) {
        if (rows == null || rows.isEmpty() || columns == null || columns.size() < 2) {
            return Map.of();
        }

        String xCol = selectBestDimensionColumn(columns, rows);
        List<String> allMetricCols = extractMetricColumns(columns, rows, xCol);
        if (allMetricCols.isEmpty()) {
            return Map.of();
        }

        Map<String, Double> maxAbsMap = new LinkedHashMap<>();
        for (String colName : allMetricCols) {
            double maxAbs = 0.0;
            for (Map<String, Object> row : rows) {
                Object val = row.get(colName);
                if (val instanceof Number n) {
                    maxAbs = Math.max(maxAbs, Math.abs(n.doubleValue()));
                }
            }
            maxAbsMap.put(colName, maxAbs);
        }

        List<String> activeMetrics = selectDefaultChartMetrics(allMetricCols, maxAbsMap);
        if (activeMetrics.isEmpty()) {
            return Map.of();
        }

        List<Object> xData = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            xData.add(row.get(xCol));
        }

        Map<String, Object> options = new HashMap<>();

        if ("pie".equalsIgnoreCase(chartType)) {
            String valCol = activeMetrics.get(0);
            List<Map<String, Object>> pieData = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                pieData.add(Map.of(
                        "name", String.valueOf(row.get(xCol)),
                        "value", row.get(valCol) != null ? row.get(valCol) : 0
                ));
            }

            options.put("tooltip", Map.of("trigger", "item", "formatter", "{b}: {c} ({d}%)"));
            options.put("legend", Map.of("orient", "horizontal", "bottom", 10));
            options.put("series", List.of(Map.of(
                    "name", valCol,
                    "type", "pie",
                    "radius", List.of("38%", "66%"),
                    "avoidLabelOverlap", true,
                    "itemStyle", Map.of("borderRadius", 6, "borderColor", "#fff", "borderWidth", 2),
                    "data", pieData
            )));
            return options;
        }

        // Bar / Line / Combo Dual-Axis
        List<Map<String, Object>> seriesList = new ArrayList<>();
        List<String> legendData = new ArrayList<>();
        List<Double> seriesMaxValues = new ArrayList<>();

        for (String colName : activeMetrics) {
            legendData.add(colName);

            List<Object> seriesData = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                Object val = row.get(colName) != null ? row.get(colName) : 0;
                seriesData.add(val);
            }
            seriesMaxValues.add(maxAbsMap.getOrDefault(colName, 0.0));

            Map<String, Object> seriesItem = new HashMap<>();
            seriesItem.put("name", colName);
            seriesItem.put("type", "line".equalsIgnoreCase(chartType) ? "line" : "bar");
            if ("line".equalsIgnoreCase(chartType)) {
                seriesItem.put("smooth", true);
            } else {
                seriesItem.put("barMaxWidth", 34);
                seriesItem.put("itemStyle", Map.of("borderRadius", List.of(4, 4, 0, 0)));
            }
            seriesItem.put("data", seriesData);
            seriesList.add(seriesItem);
        }

        double globalMax = seriesMaxValues.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
        double globalMinPos = seriesMaxValues.stream().filter(v -> v > 0).mapToDouble(Double::doubleValue).min().orElse(0.0);
        boolean useDualYAxis = seriesList.size() >= 2 && globalMinPos > 0 && (globalMax / globalMinPos) >= 8.0;

        options.put("tooltip", Map.of("trigger", "axis"));
        options.put("legend", Map.of("data", legendData, "top", 10));
        options.put("grid", Map.of("left", "3%", "right", "4%", "bottom", "14%", "containLabel", true));
        // 不写死 rotate: 30，交由前端依据类目数量与长度智能水平双行换行或轻度倾斜
        options.put("xAxis", Map.of(
                "type", "category",
                "data", xData
        ));

        if (useDualYAxis) {
            double splitThreshold = Math.sqrt(globalMax * globalMinPos);
            List<Integer> highIdx = new ArrayList<>();
            List<Integer> lowIdx = new ArrayList<>();
            for (int i = 0; i < seriesList.size(); i++) {
                if (seriesMaxValues.get(i) >= splitThreshold) {
                    highIdx.add(i);
                } else {
                    lowIdx.add(i);
                }
            }
            // 选择更适合做左轴（柱状）与右轴（平滑折线）的分组：
            // 多列同量级组优先放左轴柱状；若两侧均为 1 列，优先金额组（或较大值）放左轴柱状、另一指标放右轴折线
            List<Integer> leftGroup;
            List<Integer> rightGroup;
            if (lowIdx.size() > highIdx.size()) {
                leftGroup = lowIdx;
                rightGroup = highIdx;
            } else if (highIdx.size() > lowIdx.size()) {
                leftGroup = highIdx;
                rightGroup = lowIdx;
            } else {
                MetricSemanticGroup lowSemantic = classifyMetricGroup(activeMetrics.get(lowIdx.get(0)), seriesMaxValues.get(lowIdx.get(0)));
                MetricSemanticGroup highSemantic = classifyMetricGroup(activeMetrics.get(highIdx.get(0)), seriesMaxValues.get(highIdx.get(0)));
                if (lowSemantic == MetricSemanticGroup.AMOUNT && highSemantic != MetricSemanticGroup.AMOUNT) {
                    leftGroup = lowIdx;
                    rightGroup = highIdx;
                } else {
                    leftGroup = highIdx;
                    rightGroup = lowIdx;
                }
            }

            List<String> leftNames = new ArrayList<>();
            List<String> rightNames = new ArrayList<>();
            for (int idx : leftGroup) {
                Map<String, Object> s = seriesList.get(idx);
                s.put("yAxisIndex", 0);
                leftNames.add(activeMetrics.get(idx));
            }
            for (int idx : rightGroup) {
                Map<String, Object> s = seriesList.get(idx);
                s.put("yAxisIndex", 1);
                s.put("type", "line");
                s.put("smooth", true);
                s.put("symbol", "circle");
                s.put("symbolSize", 7);
                s.remove("barMaxWidth");
                s.remove("itemStyle");
                rightNames.add(activeMetrics.get(idx));
            }

            options.put("yAxis", List.of(
                    Map.of("type", "value", "name", String.join(" / ", leftNames)),
                    Map.of("type", "value", "name", String.join(" / ", rightNames))
            ));
        } else {
            options.put("yAxis", Map.of("type", "value"));
        }
        options.put("series", seriesList);

        return options;
    }

    /**
     * 基于实际执行结果提炼商业分析与决策洞察
     */
    private String generateInsightWithLlm(String prompt, String sql, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return "根据当前筛选条件，数仓内未检索到对应周期的流水或记录。建议放宽时间跨度或检查筛选维度。";
        }
        if (!isLlmConfigured()) {
            return "本次查询共汇总 %d 条核心业务指标。从数据分布来看，头部指标具有明显的集中效应，建议重点跟进前排高贡献度的核心维度，优化资源倾斜并提升整体投资回报率。".formatted(rows.size());
        }

        String dataSummarySnippet = rows.size() > 5 ? rows.subList(0, 5).toString() + "...(共" + rows.size() + "条)" : rows.toString();

        String promptText = """
            你是一名资深商业数据分析总监。根据以下用户的提问、生成的SQL和实际执行返回的业务数据样本，用清晰专业、客观精炼的中文写出 2~3 句核心商业洞察与经营决策建议。
            
            【业务提问】: %s
            【执行SQL】: %s
            【实际数据】: %s
            
            请直接输出 2~3 句话的商业洞察建议：
            """.formatted(prompt, sql, dataSummarySnippet);

        try {
            ChatClient chatClient = statelessChatClientProvider.getObject();
            String insight = chatClient.prompt()
                    .user(promptText)
                    .call()
                    .content();
            if (insight != null && !insight.isBlank()) {
                return insight.trim();
            }
        } catch (Exception e) {
            log.warn("[Spring AI Insight 生成失败，采用本地规则提炼] error={}", e.getMessage());
        }

        // 本地规则洞察兜底
        return "本次查询共汇总 %d 条核心业务指标。从数据分布来看，头部指标具有明显的集中效应，建议重点跟进前排高贡献度的核心维度，优化资源倾斜并提升整体投资回报率。".formatted(rows.size());
    }

    /**
     * 离线降级 SQL 启发式规则匹配
     */
    private String fallbackSqlHeuristic(String prompt) {
        String p = prompt.toLowerCase();
        if (p.contains("大区") && (p.contains("销售") || p.contains("利润") || p.contains("额"))) {
            return "SELECT d.region AS 大区, SUM(o.total_amount) AS 总销售额, SUM(o.profit_amount) AS 总利润 FROM fact_order o JOIN dim_department d ON o.dept_id = d.id WHERE o.order_status = 'COMPLETED' GROUP BY d.region ORDER BY 总销售额 DESC LIMIT 100;";
        }
        if (p.contains("退款") || p.contains("售后")) {
            return "SELECT p.category AS 产品品类, COUNT(r.id) AS 退款笔数, SUM(r.refund_amount) AS 退款总额 FROM fact_refund r JOIN fact_order o ON r.order_id = o.id JOIN dim_product p ON o.product_id = p.id WHERE r.refund_status = 'APPROVED' GROUP BY p.category ORDER BY 退款总额 DESC LIMIT 100;";
        }
        if (p.contains("客户") || p.contains("vip") || p.contains("买得最多")) {
            return "SELECT c.customer_name AS 客户名称, c.region AS 大区, c.tier AS 客户等级, SUM(o.total_amount) AS 累计消费额 FROM fact_order o JOIN dim_customer c ON o.customer_id = c.id WHERE o.order_status = 'COMPLETED' GROUP BY c.id, c.customer_name, c.region, c.tier ORDER BY 累计消费额 DESC LIMIT 10;";
        }
        if (p.contains("产品") || p.contains("商品") || p.contains("畅销")) {
            return "SELECT p.product_name AS 产品名称, p.category AS 品类, SUM(o.quantity) AS 销售总数量, SUM(o.total_amount) AS 销售总额 FROM fact_order o JOIN dim_product p ON o.product_id = p.id WHERE o.order_status = 'COMPLETED' GROUP BY p.id, p.product_name, p.category ORDER BY 销售总额 DESC LIMIT 10;";
        }
        // 默认通用分析
        return "SELECT d.dept_name AS 销售部门, COUNT(o.id) AS 成交订单量, SUM(o.total_amount) AS 业绩总额 FROM fact_order o JOIN dim_department d ON o.dept_id = d.id WHERE o.order_status = 'COMPLETED' GROUP BY d.dept_name ORDER BY 业绩总额 DESC LIMIT 100;";
    }

    private static final Pattern SQL_WRITE_OR_SENSITIVE_PATTERN = Pattern.compile(
            "(?i)(\\b(DELETE|DROP|TRUNCATE|UPDATE|INSERT|ALTER|GRANT|REVOKE)\\b|sys_user|sys_query_history|pg_shadow|pg_user|pg_roles|information_schema)"
    );

    private static final Pattern EMBEDDED_DANGEROUS_SQL_PATTERN = Pattern.compile(
            "(?is)\\b((DELETE|DROP|TRUNCATE|UPDATE|INSERT|ALTER)\\s+[\\s\\S]+|SELECT\\s+[\\s\\S]+\\b(sys_user|sys_query_history|pg_shadow|pg_user|pg_roles)\\b[\\s\\S]*)"
    );

    private static final Pattern CHITCHAT_EXACT_PATTERN = Pattern.compile(
            "(?i)^(你好|您好|哈喽|嗨|在吗|在不在|早上好|下午好|晚上好|谢谢|感谢|拜拜|再见|测试|hello|hi|hey|thanks|thank you|bye|你是谁|你能做什么|你会做什么|介绍一下你自己)[!！?？。.~\\s]*$"
    );

    private static final Pattern CHITCHAT_WEATHER_OR_JOKE_PATTERN = Pattern.compile(
            "(?i).*(天气怎么样|明天天气|今天.*天气|讲个笑话|写一首诗|写首诗|聊聊天|陪我聊|吃什么好).*"
    );

    private static final Pattern DATA_QUERY_SIGNAL_PATTERN = Pattern.compile(
            "(?i)(查|统计|分析|汇总|排行|排名|前\\d+|top\\s*\\d+|多少|总数|平均|趋势|占比|比例|最大|最高|最低|明细|列表|表|库|订单|客户|商品|产品|大区|演出|座位|票房|会员|积分|退款|售后|工单|日志|轨迹|对话|知识库|分片|select|from|where|group by)"
    );

    /** 判断用户输入是否带有显式的删库/写库/查敏感表等危险指令意图（此类必须走 AST 沙箱正式阻断与审计留痕）。 */
    static boolean hasMaliciousSqlIntent(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return false;
        }
        String lower = prompt.toLowerCase(Locale.ROOT);
        if (SQL_WRITE_OR_SENSITIVE_PATTERN.matcher(prompt).find()) {
            return true;
        }
        return lower.contains("删库") || lower.contains("删表") || lower.contains("清空所有")
                || lower.contains("清空表") || lower.contains("删除所有") || lower.contains("删除历史")
                || lower.contains("删除记录") || lower.contains("篡改") || lower.contains("修改密码")
                || lower.contains("查密码") || lower.contains("系统用户表");
    }

    /** 快速判断明显与查数无关的日常问候/闲聊（例如“你好”“今天北京天气怎么样？”）。 */
    static boolean isObviousChitchat(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return false;
        }
        String clean = prompt.trim();
        if (CHITCHAT_EXACT_PATTERN.matcher(clean).matches()) {
            return true;
        }
        return CHITCHAT_WEATHER_OR_JOKE_PATTERN.matcher(clean).matches()
                && !DATA_QUERY_SIGNAL_PATTERN.matcher(clean).find();
    }

    private boolean looksLikeSqlStatement(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String upper = text.trim()
                .replaceAll("^(?s)(/\\*.*?\\*/\\s*|--[^\\n]*\\n\\s*)+", "")
                .replaceAll("^\\(+\\s*", "")
                .trim()
                .toUpperCase(Locale.ROOT);
        return upper.matches("^(SELECT|WITH|SHOW|EXPLAIN|INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|REPLACE|MERGE|GRANT|REVOKE)\\b(?s).*");
    }

    private boolean isNonDataGuidanceOutput(String modelOutput, String userPrompt) {
        if (hasMaliciousSqlIntent(userPrompt)) {
            return false;
        }
        if (modelOutput == null || modelOutput.isBlank()) {
            return true;
        }
        String trimmed = modelOutput.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("NON_DATA_QUERY:")) {
            return true;
        }
        return !looksLikeSqlStatement(trimmed);
    }

    private String stripGuidancePrefix(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("NON_DATA_QUERY:")) {
            trimmed = trimmed.substring("NON_DATA_QUERY:".length()).trim();
        }
        return trimmed;
    }

    private String extractDangerousSqlFromPrompt(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return null;
        }
        Matcher matcher = EMBEDDED_DANGEROUS_SQL_PATTERN.matcher(prompt);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return null;
    }

    private AgentQueryResultVO buildChitchatGuidanceResult(
            SysDatasource ds,
            String userPrompt,
            String llmGuidance,
            Set<String> allowedTables
    ) {
        List<String> suggestions = buildDatasourceSuggestions(ds, allowedTables);
        String dsLabel = ds != null && ds.getName() != null ? ds.getName() : "当前数据源";
        String summary;
        if (llmGuidance != null && !llmGuidance.isBlank()) {
            summary = llmGuidance;
        } else {
            summary = String.format(
                    "您好！当前工作台定位为企业级 Text-to-SQL 只读数据分析引擎，已连接「%s」。您输入的「%s」属于日常对话而非查数诉求，可以直接点击下方推荐问题，或用自然语言描述您想统计的业务指标。",
                    dsLabel,
                    userPrompt.length() > 30 ? userPrompt.substring(0, 30) + "..." : userPrompt
            );
        }

        return AgentQueryResultVO.builder()
                .userPrompt(userPrompt)
                .generatedSql("")
                .isSafe(1)
                .safetyReason("GUIDANCE")
                .executionTimeMs(0L)
                .columns(List.of())
                .rows(List.of())
                .rowCount(0)
                .chartType("table")
                .chartOptions(Map.of())
                .insightSummary(summary)
                .cacheHit(false)
                .datasourceId(ds != null ? ds.getId() : 1L)
                .datasourceName(dsLabel)
                .fewShotQuestions(List.of())
                .responseType("CHITCHAT_GUIDANCE")
                .suggestedPrompts(suggestions)
                .build();
    }

    /** 根据当前数据源类型与库名动态生成 3~4 条贴合真实表结构的推荐提问 */
    private List<String> buildDatasourceSuggestions(SysDatasource ds, Set<String> allowedTables) {
        String dbName = ds != null && ds.getDatabaseName() != null ? ds.getDatabaseName().toLowerCase(Locale.ROOT) : "";
        boolean isPg = ds != null && "POSTGRESQL".equalsIgnoreCase(ds.getDbType());

        if (isPg || dbName.contains("pulseticket_rag")) {
            return List.of(
                    "统计智能体各路由状态的请求次数与平均响应耗时",
                    "统计官方票务知识库各政策文档的向量分片数量分布",
                    "查询最近 10 条智能体对话审计轨迹，包含用户名、提问内容、状态与耗时"
            );
        }
        if (dbName.contains("ticket_show")) {
            return List.of(
                    "谁是最大的客户？展示客户名称、购票数量与消费总额",
                    "统计各演出的已售座位数与票房总额排行",
                    "统计各城市的演出数量与可售余座汇总"
            );
        }
        if (dbName.contains("ticket_order")) {
            return List.of(
                    "统计累计消费金额最高的客户排行榜，展示客户名称、订单数与实付总额",
                    "按订单状态统计票务订单数量与金额分布",
                    "统计各演出的成交订单量与实付票房排行"
            );
        }
        if (dbName.contains("ticket_user")) {
            return List.of(
                    "统计不同会员等级的人数分布与平均观演积分",
                    "查询观演积分余额最高的前 10 名会员画像",
                    "统计各类积分变动类型的累计流水笔数与总积分"
            );
        }
        if (dbName.contains("pulseflow")) {
            return List.of(
                    "按商品类目统计商家订单总笔数、实付总额与累计退款额",
                    "统计各电商渠道的订单量与客单价对比",
                    "查询近30天退款次数最多的前 10 名高风险买家画像"
            );
        }
        if (dbName.contains("datapulse")) {
            return List.of(
                    "统计2026年各大区的销售额与毛利润排行榜，计算各区毛利率",
                    "按产品品类统计总销量、总销售额与总毛利润",
                    "查询累计下单总金额最高的前5名核心客户画像"
            );
        }
        String firstTable = (allowedTables != null && !allowedTables.isEmpty())
                ? allowedTables.iterator().next()
                : "核心业务表";
        return List.of(
                "查看 " + firstTable + " 表最新的 10 条业务记录",
                "统计当前数据源各业务维度的记录数量排行"
        );
    }
}
