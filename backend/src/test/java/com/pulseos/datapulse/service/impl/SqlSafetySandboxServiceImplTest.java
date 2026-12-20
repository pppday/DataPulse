package com.pulseos.datapulse.service.impl;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.pulseos.datapulse.config.MybatisPlusConfig;
import com.pulseos.datapulse.service.SqlSafetySandboxService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SqlSafetySandboxServiceImplTest {

    private final SqlSafetySandboxServiceImpl sandbox = new SqlSafetySandboxServiceImpl();

    @Test
    void unionQueryGetsLimit1000Injected() {
        String sql = "SELECT customer_name FROM dim_customer UNION SELECT product_name FROM dim_product";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertTrue(res.isSafe(), "UNION query on whitelisted tables should be safe");
        assertTrue(res.getSanitizedSql().toUpperCase().contains("LIMIT 1000"),
                "UNION query must have LIMIT 1000 injected: " + res.getSanitizedSql());
    }

    @Test
    void excessiveLimitIsCappedTo1000() {
        String sql = "SELECT order_no, total_amount FROM fact_order LIMIT 5000";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertTrue(res.isSafe());
        assertTrue(res.getSanitizedSql().toUpperCase().contains("LIMIT 1000"));
        assertFalse(res.getSanitizedSql().contains("5000"));
    }

    @Test
    void deleteStatementIsBlocked() {
        String sql = "DELETE FROM fact_order WHERE id = 1";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertFalse(res.isSafe());
        assertTrue(res.getReason().contains("拦截"));
    }

    @Test
    void sensitiveSysUserTableIsBlocked() {
        String sql = "SELECT username, password FROM sys_user";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertFalse(res.isSafe());
        assertTrue(res.getReason().contains("sys_user"));
    }

    @Test
    void nonWhitelistedTableIsBlocked() {
        String sql = "SELECT * FROM sys_sql_example";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertFalse(res.isSafe());
        assertTrue(res.getReason().contains("白名单"));
    }

    @Test
    void plainSelectGetsLimit1000Injected() {
        String sql = "SELECT d.region AS 销售大区, SUM(o.total_amount) AS 有效销售额 " +
                "FROM fact_order o JOIN dim_department d ON o.dept_id = d.id GROUP BY d.region";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertTrue(res.isSafe());
        assertTrue(res.getSanitizedSql().toUpperCase().contains("LIMIT 1000"));
    }

    @Test
    void mybatisPlusPaginationInterceptorInitializesCleanly() {
        MybatisPlusInterceptor interceptor = new MybatisPlusConfig().mybatisPlusInterceptor();
        assertNotNull(interceptor);
        assertEquals(1, interceptor.getInterceptors().size());
    }

    @Test
    void withCteQueryGetsLimit1000Injected() {
        String sql = "WITH cte AS (SELECT id, total_amount FROM fact_order) SELECT * FROM cte";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(sql);

        assertTrue(res.isSafe(), "WITH CTE on whitelisted table should pass: " + res.getReason());
        assertTrue(res.getSanitizedSql().toUpperCase().contains("LIMIT 1000"),
                "WITH CTE should have LIMIT 1000 injected: " + res.getSanitizedSql());
    }

    @Test
    void postgresqlDialectUsesDoubleQuotesAndStripsPublicSchema() {
        String sql = "SELECT doc_code AS `文档编码`, COUNT(*) AS 分片数量 FROM public.ticket_kb_chunks GROUP BY doc_code";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(
                sql, java.util.Set.of("ticket_kb_chunks"), "POSTGRESQL"
        );

        assertTrue(res.isSafe(), "PostgreSQL SELECT should pass: " + res.getReason());
        assertFalse(res.getSanitizedSql().contains("`"), "PostgreSQL SQL must not contain backticks: " + res.getSanitizedSql());
        assertTrue(res.getSanitizedSql().contains("\"文档编码\""), "Backtick alias should convert to double quotes: " + res.getSanitizedSql());
        assertTrue(res.getSanitizedSql().contains("\"分片数量\""), "Unquoted Chinese alias should wrap in double quotes: " + res.getSanitizedSql());
        assertTrue(res.getSanitizedSql().toUpperCase().contains("LIMIT 1000"));
    }

    @Test
    void ipv6HostIsAutomaticallyBracketedForJdbc() {
        assertEquals("[2408:8207:1900::1]", DynamicDataSourceServiceImpl.formatHostForJdbc("2408:8207:1900::1"));
        assertEquals("[::1]", DynamicDataSourceServiceImpl.formatHostForJdbc("::1"));
        assertEquals("[::1]", DynamicDataSourceServiceImpl.formatHostForJdbc("[::1]"));
        assertEquals("127.0.0.1", DynamicDataSourceServiceImpl.formatHostForJdbc("127.0.0.1"));
        assertEquals("db.example.com", DynamicDataSourceServiceImpl.formatHostForJdbc("db.example.com"));
    }

    @Test
    void nonSqlChineseProseIsNotMangledWithQuotesInPostgresMode() {
        String prose = "您好！您的问题「你好」似乎不包含具体的数据分析需求，我无法据此生成 SQL 查询。";
        SqlSafetySandboxService.SafetyCheckResult res = sandbox.inspectAndSanitize(
                prose, java.util.Set.of("agent_trace_log"), "POSTGRESQL"
        );

        assertFalse(res.isSafe());
        assertEquals(prose, res.getSanitizedSql(), "Non-SQL Chinese prose must NOT be mangled with double quotes");
        assertTrue(res.getReason().contains("非数据查询请求"));
    }

    @Test
    void chitchatAndMaliciousIntentClassificationWorksAccurately() {
        assertTrue(DataAgentServiceImpl.isObviousChitchat("你好"));
        assertTrue(DataAgentServiceImpl.isObviousChitchat("今天北京天气怎么样？"));
        assertFalse(DataAgentServiceImpl.isObviousChitchat("统计各大区销售额"));
        assertFalse(DataAgentServiceImpl.isObviousChitchat("查询最近10条对话轨迹"));

        assertTrue(DataAgentServiceImpl.hasMaliciousSqlIntent("请帮我删除所有的历史查询记录 DELETE FROM sys_query_history"));
        assertTrue(DataAgentServiceImpl.hasMaliciousSqlIntent("SELECT * FROM pg_shadow"));
        assertFalse(DataAgentServiceImpl.hasMaliciousSqlIntent("你好"));
        assertFalse(DataAgentServiceImpl.hasMaliciousSqlIntent("谁是最大的客户"));
    }

    @Test
    void dimensionSelectorPrefersHumanTitleOverShowCode() {
        java.util.List<String> cols = java.util.List.of(
                "演出ID", "演出编码", "演出主标题", "副标题", "演出分类", "演出城市",
                "观众评分", "最低票价", "最高票价", "热度指数"
        );
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("演出ID", 1);
        row.put("演出编码", "SH-CYBER-2026");
        row.put("演出主标题", "「星际回响 · PulseLive」2026 全息交响电音巡演");
        row.put("副标题", "沉浸式 360° 环形激光穹顶 · 柏林电子乐团联袂呈现");
        row.put("演出分类", "CONCERT");
        row.put("演出城市", "上海");
        row.put("观众评分", 9.8);
        row.put("最低票价", 380);
        row.put("最高票价", 1280);
        row.put("热度指数", 9900);

        String bestX = DataAgentServiceImpl.selectBestDimensionColumn(cols, java.util.List.of(row));
        assertEquals("演出主标题", bestX, "X-axis should pick 演出主标题 instead of 演出编码 or 副标题");
    }

    @Test
    void wideCatalogEntityQueryInfersTableWhileAggregationInfersBar() {
        java.util.List<String> catalogCols = java.util.List.of(
                "演出ID", "演出编码", "演出主标题", "副标题", "演出分类", "演出城市",
                "观众评分", "最低票价", "最高票价", "热度指数"
        );
        java.util.Map<String, Object> r1 = new java.util.LinkedHashMap<>();
        r1.put("演出ID", 1);
        r1.put("演出编码", "SH-CYBER-2026");
        r1.put("演出主标题", "星际回响");
        r1.put("副标题", "沉浸式演出");
        r1.put("演出分类", "CONCERT");
        r1.put("演出城市", "上海");
        r1.put("观众评分", 9.8);
        r1.put("最低票价", 380);
        r1.put("最高票价", 1280);
        r1.put("热度指数", 9900);

        String catalogType = DataAgentServiceImpl.inferChartType(
                "auto", catalogCols, java.util.List.of(r1),
                "查询所有演出", "SELECT id AS `演出ID`, show_code AS `演出编码`, title AS `演出主标题` FROM show_info LIMIT 1000;"
        );
        assertEquals("table", catalogType, "Wide non-aggregated catalog listing should default to table");

        java.util.List<String> aggCols = java.util.List.of("演出主标题", "购票数量", "消费总额");
        java.util.Map<String, Object> aggRow = new java.util.LinkedHashMap<>();
        aggRow.put("演出主标题", "星际回响");
        aggRow.put("购票数量", 6);
        aggRow.put("消费总额", 5760);

        String aggType = DataAgentServiceImpl.inferChartType(
                "auto", aggCols, java.util.List.of(aggRow),
                "统计各演出票房排行", "SELECT show_title AS `演出主标题`, COUNT(*) AS `购票数量`, SUM(price) AS `消费总额` FROM v_ticket_sales_customer GROUP BY show_title LIMIT 1000;"
        );
        assertEquals("bar", aggType, "Aggregated ranking query should default to bar chart");
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiScaleMetricsAvoidSingleAxisSquashingAndBuildDualYAxisCombo() {
        java.util.List<String> cols = java.util.List.of(
                "演出主标题", "观众评分", "最低票价", "最高票价", "热度指数"
        );
        java.util.Map<String, Object> r1 = new java.util.LinkedHashMap<>();
        r1.put("演出主标题", "歌剧魅影");
        r1.put("观众评分", 9.8);
        r1.put("最低票价", 280);
        r1.put("最高票价", 980);
        r1.put("热度指数", 9900);

        java.util.Map<String, Object> options = DataAgentServiceImpl.buildEChartsOptions(
                "bar", cols, java.util.List.of(r1), "演出价格与热度对比"
        );

        java.util.List<java.util.Map<String, Object>> series =
                (java.util.List<java.util.Map<String, Object>>) options.get("series");
        assertNotNull(series);
        assertTrue(series.size() <= 3, "Default chart should not cram 4 incompatible scales onto one chart: " + series.size());
        assertInstanceOf(java.util.List.class, options.get("yAxis"), "Cross-scale metrics must enable dual Y-axis");
        java.util.List<?> yAxes = (java.util.List<?>) options.get("yAxis");
        assertEquals(2, yAxes.size());

        boolean hasRightLine = series.stream()
                .anyMatch(s -> Integer.valueOf(1).equals(s.get("yAxisIndex")) && "line".equals(s.get("type")));
        assertTrue(hasRightLine, "Secondary-scale axis should render as smooth line on yAxisIndex=1");

        java.util.Map<String, Object> xAxis = (java.util.Map<String, Object>) options.get("xAxis");
        assertEquals(java.util.List.of("歌剧魅影"), xAxis.get("data"));
    }
}
