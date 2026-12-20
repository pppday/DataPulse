<template>
  <div class="space-y-6">
    <!-- Top Architectural Header & Presets -->
    <PageHeader
      :icon="Terminal"
      eyebrow="Query Studio"
      title="智能数据分析工作台"
      badge="AST 只读沙箱防护"
      badge-tone="success"
      description="输入业务分析诉求，AI 依据数仓字典自动生成合规 SQL，并直出可视化图表与关键商业洞察。"
    >
      <template #actions>
        <div class="flex items-center space-x-3 text-xs">
          <DatasourceSelect
            :model-value="datasourceStore.currentDatasourceId"
            :datasources="datasourceStore.datasources"
            variant="labeled"
            align="right"
            @change="handleDatasourceChange"
          />

          <div class="rounded-xl border border-slate-200/90 bg-white px-3 py-2 shadow-2xs text-slate-700 hidden sm:block">
            <div class="text-[10px] text-slate-400 leading-none">加速缓存</div>
            <div class="text-xs font-semibold text-pine-700 flex items-center space-x-1 mt-1">
              <Zap class="w-3.5 h-3.5 text-accent-500" />
              <span>Redis 毫秒直出</span>
            </div>
          </div>
        </div>
      </template>

      <!-- Quick Preset Prompt Chips (Adapted to Current Datasource) -->
      <div>
        <div class="text-xs font-medium text-slate-500 mb-2.5 flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center space-x-1.5">
            <Compass class="w-3.5 h-3.5 text-slate-400" />
            <span>推荐业务场景分析（针对当前数据源，点击快速生成）：</span>
          </div>
          <span v-if="datasourceStore.currentDatasource" class="text-[11px] font-mono text-slate-400">
            {{ datasourceStore.currentDatasource.databaseName }} · {{ isPgDatasource ? 'PostgreSQL 16' : 'MySQL 8.0' }}
          </span>
        </div>
        <div class="flex flex-wrap gap-2">
          <button
            v-for="(preset, index) in promptPresets"
            :key="index"
            @click="selectPreset(preset.prompt)"
            type="button"
            class="text-left"
            :class="preset.isThreat
              ? 'dp-chip-danger'
              : (preset.isCacheTest ? 'dp-chip-warning' : (preset.isInfo ? 'dp-chip-info' : 'dp-chip'))"
          >
            <component :is="preset.icon" class="w-3.5 h-3.5 flex-shrink-0 opacity-80" />
            <span>{{ preset.label }}</span>
          </button>
        </div>
      </div>
    </PageHeader>

    <!-- Query Input Card -->
    <div class="dp-card p-6 space-y-4 dp-rise" style="animation-delay: 60ms">
      <!-- Input Mode Switcher -->
      <div class="flex flex-col sm:flex-row sm:items-center justify-between gap-2">
        <div class="dp-segment w-fit">
          <button
            type="button"
            @click="inputMode = 'nl'"
            class="dp-segment-item"
            :class="{ 'dp-segment-item-active': inputMode === 'nl' }"
          >
            <MessageSquare class="w-3.5 h-3.5" :class="inputMode === 'nl' ? 'text-accent-600' : 'text-slate-400'" />
            <span>自然语言查询 (Text-to-SQL)</span>
          </button>
          <button
            type="button"
            @click="inputMode = 'sql'"
            class="dp-segment-item"
            :class="{ 'dp-segment-item-active': inputMode === 'sql' }"
          >
            <Code2 class="w-3.5 h-3.5" :class="inputMode === 'sql' ? 'text-pine-600' : 'text-slate-400'" />
            <span>自主编写 SQL (AST只读审查)</span>
          </button>
        </div>

        <span class="text-[11px] text-slate-400">
          {{ inputMode === 'nl' ? '支持任意业务提问（如“查所有商品”），由大模型推导只读 SQL' : '支持手工编写 SELECT 查询，由 JSqlParser 严格拦截变更并路由执行' }}
        </span>
      </div>

      <form @submit.prevent="handleSubmit" class="space-y-3">
        <!-- Natural Language Textarea -->
        <div
          v-if="inputMode === 'nl'"
          class="rounded-xl border border-slate-200 bg-slate-50/40 transition focus-within:bg-white focus-within:border-ink-900 focus-within:ring-4 focus-within:ring-ink-900/5"
        >
          <textarea
            v-model="queryInput"
            rows="3"
            :placeholder="nlPlaceholder"
            class="block w-full resize-none bg-transparent px-4 py-3.5 text-sm leading-relaxed text-ink-900 placeholder:text-slate-400 focus:outline-none"
            :disabled="loading"
            @keydown.enter="handleNlEnterKey"
          ></textarea>
        </div>

        <!-- Direct SQL Textarea -->
        <div v-else class="relative">
          <textarea
            v-model="directSqlInput"
            rows="4"
            placeholder="请输入自定义 SELECT SQL 语句（例如：SELECT id, name, price, sold FROM item WHERE sold > 0 ORDER BY sold DESC LIMIT 20;）..."
            class="dp-code block w-full p-4 font-mono text-[13px] leading-relaxed placeholder:text-slate-500 focus:outline-none focus:ring-2 focus:ring-accent-400/50 resize-none"
            :disabled="loading"
            @keydown.enter.ctrl="handleSubmit"
          ></textarea>
        </div>

        <div class="flex flex-col sm:flex-row items-center justify-between gap-3">
          <div v-if="inputMode === 'nl'" class="text-xs text-slate-400 flex flex-wrap items-center gap-x-2 gap-y-1">
            <span>按</span>
            <kbd class="dp-kbd">Enter</kbd>
            <span>生成并执行 SQL ·</span>
            <kbd class="dp-kbd">Shift + Enter</kbd>
            <span>换行 · 受 AST 白名单只读沙箱保护</span>
          </div>
          <div v-else class="text-xs text-slate-400 flex items-center space-x-2">
            <span>支持快捷键</span>
            <kbd class="dp-kbd">Ctrl + Enter</kbd>
            <span>直接发起执行 · 依然受 AST 白名单只读沙箱保护</span>
          </div>

          <div class="flex items-center space-x-2.5 w-full sm:w-auto justify-end">
            <button
              v-if="(inputMode === 'nl' && queryInput) || (inputMode === 'sql' && directSqlInput)"
              @click="clearInput"
              type="button"
              class="dp-btn-ghost"
            >
              清空
            </button>
            <button
              type="submit"
              :disabled="loading || (inputMode === 'nl' ? !queryInput.trim() : !directSqlInput.trim())"
              class="dp-btn-primary flex-1 sm:flex-none px-5 py-2.5 text-xs"
            >
              <Loader2 v-if="loading" class="w-4 h-4 animate-spin" />
              <Play v-else class="w-3.5 h-3.5 fill-current" />
              <span>{{ loading ? '执行与AST审查中...' : (inputMode === 'nl' ? '生成 SQL 并执行' : '执行此 SQL (只读审查)') }}</span>
            </button>
          </div>
        </div>
      </form>
    </div>

    <!-- Restrained Architectural Loading Panel -->
    <div v-if="loading" class="dp-card p-7 space-y-4 dp-rise">
      <div class="flex items-center justify-center space-x-2.5">
        <Loader2 class="w-4 h-4 animate-spin text-accent-600" />
        <h3 class="dp-section-title">智能分析流水线执行中...</h3>
      </div>

      <div class="flex flex-wrap justify-center items-center gap-1.5">
        <template v-for="(step, idx) in pipelineSteps" :key="step">
          <span class="dp-badge-neutral">{{ step }}</span>
          <ChevronRight v-if="idx < pipelineSteps.length - 1" class="w-3 h-3 text-slate-300" />
        </template>
      </div>

      <div class="mx-auto h-[2px] w-full max-w-md overflow-hidden rounded-full bg-slate-200">
        <div class="h-full w-1/3 rounded-full bg-ink-900 animate-indeterminate"></div>
      </div>
    </div>

    <!-- Query Results Presentation -->
    <div v-if="result && !loading" class="space-y-6">
      <!-- State A: Friendly Non-SQL Chitchat / Guidance Card (Never shown as a scary red security attack) -->
      <div
        v-if="isGuidanceResult"
        class="dp-card p-6 border-l-[3px] border-l-accent-500 space-y-4 dp-rise"
      >
        <div class="flex flex-col sm:flex-row sm:items-start justify-between gap-4">
          <div class="flex items-start space-x-3.5">
            <div class="w-9 h-9 rounded-xl border bg-accent-50 text-accent-700 border-accent-200/80 flex items-center justify-center flex-shrink-0 mt-0.5">
              <MessageSquare class="w-4 h-4" />
            </div>
            <div class="space-y-1.5">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-sm font-semibold text-ink-900">
                  智能交互引导 · 非数据查询请求
                </span>
                <span class="dp-badge-accent uppercase">
                  GUIDANCE
                </span>
              </div>
              <p class="text-[13px] leading-relaxed text-slate-600 max-w-3xl">
                {{ result.insightSummary }}
              </p>
            </div>
          </div>

          <div class="inline-flex items-center px-3 py-1.5 rounded-xl bg-slate-50/80 border border-slate-200/70 text-xs flex-shrink-0 self-start">
            <span class="text-slate-400">当前数仓:</span>
            <span class="ml-1.5 font-semibold text-ink-900">{{ result.datasourceName || '核心数仓' }}</span>
          </div>
        </div>

        <div
          v-if="result.suggestedPrompts && result.suggestedPrompts.length > 0"
          class="pt-4 border-t border-slate-100 space-y-2.5"
        >
          <div class="text-[11px] font-medium text-slate-400 flex items-center gap-1.5">
            <Compass class="w-3.5 h-3.5 text-accent-600" />
            <span>试试直接分析当前数据源的真实业务问题（点击立即执行）：</span>
          </div>
          <div class="flex flex-wrap gap-2">
            <button
              v-for="(q, idx) in result.suggestedPrompts"
              :key="idx"
              type="button"
              @click="selectPreset(q)"
              class="dp-chip hover:border-accent-400 hover:bg-accent-50/40"
            >
              <Play class="w-3 h-3 text-accent-600 flex-shrink-0" />
              <span>{{ q }}</span>
            </button>
          </div>
        </div>
      </div>

      <!-- State B & C: Standard SQL Execution Pass OR AST Security Block -->
      <template v-else>
      <!-- Status & Telemetry Header Bar -->
      <div
        class="dp-card p-4 border-l-[3px] flex flex-col md:flex-row md:items-center justify-between gap-4 dp-rise"
        :class="result.isSafe === 1 ? 'border-l-pine-600' : 'border-l-crimson-500'"
      >
        <div class="flex items-start space-x-3 min-w-0">
          <div
            class="w-9 h-9 rounded-xl border flex items-center justify-center flex-shrink-0 mt-0.5"
            :class="result.isSafe === 1
              ? 'bg-pine-50 text-pine-700 border-pine-200/80'
              : 'bg-crimson-50 text-crimson-600 border-crimson-200/80'"
          >
            <ShieldCheck v-if="result.isSafe === 1" class="w-4 h-4" />
            <ShieldAlert v-else class="w-4 h-4" />
          </div>
          <div class="min-w-0">
            <div class="flex flex-wrap items-center gap-2">
              <span class="text-sm font-semibold" :class="result.isSafe === 1 ? 'text-ink-900' : 'text-crimson-700'">
                {{ result.isSafe === 1 ? 'AST 语法安全沙箱：审核通过' : 'AST 语法安全沙箱：阻断拦截' }}
              </span>
              <span
                class="uppercase"
                :class="result.isSafe === 1 ? 'dp-badge-success' : 'dp-badge-danger'"
              >
                {{ result.isSafe === 1 ? 'PASS' : 'BLOCKED' }}
              </span>

              <!-- Redis Cache Hit Badge -->
              <span v-if="result.cacheHit" class="dp-badge-warning">
                <Zap class="w-3 h-3 text-accent-600" />
                <span>Redis 语义指纹命中 (1ms 极速响应)</span>
              </span>
            </div>
            <p
              class="text-xs mt-1 leading-relaxed"
              :class="result.isSafe === 1 ? 'text-slate-500' : 'text-crimson-700/90 font-medium'"
            >
              {{ result.isSafe === 1
                ? (result.cacheHit
                    ? '已直接从 Redis 6379 提取全量分析结果，免除大模型 Token 与底层数仓计算开销。'
                    : '已完成只读指令核验、表白名单校验与 LIMIT 1000 自动安全上限收敛。')
                : (result.safetyReason || '该操作已被沙箱拦截，未向底层数仓发送任何危险请求，保障数据资产绝对只读安全。') }}
            </p>
            <p v-if="result.isSafe !== 1" class="text-[11px] mt-0.5 text-slate-400">
              未向底层数仓发送任何危险请求，本次拦截已自动记录至【SQL 安全审计】台账。
            </p>
          </div>
        </div>

        <!-- Telemetry Strip -->
        <div class="grid grid-cols-2 sm:inline-flex items-center divide-y sm:divide-y-0 sm:divide-x divide-slate-200/80 bg-slate-50/80 border border-slate-200/70 rounded-xl text-xs flex-shrink-0">
          <div class="px-3 py-1.5">
            <span class="text-slate-400">数据源:</span>
            <span class="ml-1 font-semibold text-ink-900">{{ result.datasourceName || '核心数仓' }}</span>
          </div>
          <div class="px-3 py-1.5">
            <span class="text-slate-400">耗时:</span>
            <span class="ml-1 font-semibold text-ink-900 tabular-nums" :class="{ 'text-accent-700': result.cacheHit }">
              {{ result.executionTimeMs }} ms
            </span>
          </div>
          <div class="px-3 py-1.5">
            <span class="text-slate-400">行数:</span>
            <span class="ml-1 font-semibold text-ink-900 tabular-nums">{{ result.rowCount }} 行</span>
          </div>
          <div class="px-3 py-1.5">
            <span class="text-slate-400">图表:</span>
            <span class="ml-1 font-semibold text-pine-700 uppercase">{{ result.chartType }}</span>
          </div>
        </div>
      </div>

      <!-- Generated SQL & AST Inspection Block (Editable, hidden when empty) -->
      <div v-if="result.generatedSql" class="dp-card p-5 space-y-3 dp-rise">
        <div class="flex flex-col sm:flex-row sm:items-center justify-between gap-3">
          <div class="flex items-center space-x-2">
            <Code2 class="w-4 h-4 text-accent-600" />
            <h3 class="dp-section-title">
              {{ result.isSafe === 1 ? '执行 SQL (支持直接修改与二次执行)' : '被拦截 SQL 明细 (可修正为只读 SELECT 后重新执行)' }}
            </h3>
            <span :class="result.isSafe === 1 ? 'dp-badge-success' : 'dp-badge-danger'">
              {{ result.isSafe === 1 ? 'AST 沙箱只读守护' : '已拦截危险指令' }}
            </span>
          </div>

          <div class="flex items-center space-x-2">
            <button
              v-if="editableSql !== result.generatedSql"
              @click="editableSql = result.generatedSql"
              type="button"
              class="dp-btn-ghost px-2.5 py-1"
              title="还原为最初生成的 SQL"
            >
              还原原 SQL
            </button>
            <button
              @click="copySql"
              type="button"
              class="dp-btn-secondary px-2.5 py-1"
            >
              <Copy class="w-3.5 h-3.5" />
              <span>{{ copied ? '已复制' : '复制代码' }}</span>
            </button>
            <button
              @click="handleExecuteCustomSql()"
              :disabled="loading || !editableSql.trim()"
              type="button"
              class="dp-btn-primary px-3.5 py-1.5"
            >
              <Play class="w-3 h-3 fill-current" />
              <span>运行修改后的 SQL</span>
            </button>
          </div>
        </div>

        <div class="dp-code p-4">
          <div class="flex items-center justify-between pb-2.5 mb-3 border-b border-white/10">
            <span class="font-mono text-[10px] font-medium uppercase tracking-[0.18em] text-[#9B958C]">
              SQL · READ-ONLY SANDBOX
            </span>
            <span class="font-mono text-[10px] text-[#78736A]">Ctrl + Enter 执行</span>
          </div>
          <textarea
            v-model="editableSql"
            rows="3"
            class="w-full bg-transparent text-[#C9E4D6] font-mono text-xs focus:outline-none resize-y leading-relaxed"
            placeholder="可在此直接修改 SQL 字段、条件或数量..."
            @keydown.enter.ctrl="handleExecuteCustomSql()"
          ></textarea>
        </div>
        <div class="flex items-center justify-between text-[11px] text-slate-400">
          <span>提示：你可自由修改条件、字段或去掉/增加条数，按 <kbd class="dp-kbd">Ctrl + Enter</kbd> 重新运行。系统严格拦截非 SELECT 指令。</span>
        </div>
      </div>

      <!-- Visual Chart Display -->
      <div v-if="result.isSafe === 1 && result.rows && result.rows.length > 0" class="dp-card p-5 space-y-4 dp-rise">
        <div class="flex flex-col sm:flex-row sm:items-center justify-between gap-3 border-b border-slate-100 pb-3">
          <div class="flex flex-wrap items-center gap-2">
            <BarChart3 class="w-4 h-4 text-accent-600" />
            <h3 class="dp-section-title">多维可视化分析交互看板</h3>
            <span
              v-if="result.chartType === 'table' && activeViewMode === 'table'"
              class="dp-badge-neutral text-[10px]"
            >
              多属性明细 · 已自动优先展示表格
            </span>
            <span
              v-else-if="activeViewMode === 'chart' && isDualAxisActive"
              class="dp-badge-accent text-[10px]"
            >
              跨量级 · 自动双 Y 轴 (柱+线)
            </span>
          </div>

          <!-- Chart Mode Switcher & Export -->
          <div class="flex items-center space-x-2.5">
            <div class="dp-segment">
              <button
                @click="activeViewMode = 'chart'"
                class="dp-segment-item"
                :class="{ 'dp-segment-item-active': activeViewMode === 'chart' }"
              >
                智能图表
              </button>
              <button
                @click="activeViewMode = 'table'"
                class="dp-segment-item"
                :class="{ 'dp-segment-item-active': activeViewMode === 'table' }"
              >
                明细数据表
              </button>
            </div>

            <!-- Export to Excel Button -->
            <button
              @click="handleExportExcel"
              :disabled="exporting"
              class="dp-btn px-3 py-1.5 font-medium active:scale-95"
              :class="exportSuccess
                ? 'bg-pine-600 text-white border border-pine-600'
                : 'bg-pine-50 text-pine-700 border border-pine-200 hover:bg-pine-100'"
              title="一键将当前分析数据导出为真实 .xlsx 表格文件"
            >
              <Check v-if="exportSuccess" class="w-3.5 h-3.5" />
              <Loader2 v-else-if="exporting" class="w-3.5 h-3.5 animate-spin" />
              <FileSpreadsheet v-else class="w-3.5 h-3.5 text-pine-700" />
              <span>{{ exporting ? '正在导出...' : (exportSuccess ? '已导出 Excel' : '导出 Excel') }}</span>
            </button>
          </div>
        </div>

        <!-- ECharts Container & Interactive Dimension / Metric / Shape Bar -->
        <div v-show="activeViewMode === 'chart'" class="w-full space-y-3">
          <template v-if="candidateMetricCols.length > 0">
            <!-- Minimalist Warm-Stone Chart Control Strip -->
            <div class="rounded-xl bg-[#FAF9F5] border border-slate-200/75 px-3.5 py-2.5 flex flex-col gap-2.5 text-xs">
              <!-- Top Row: Chart Shape + X Dimension Switcher -->
              <div class="flex flex-wrap items-center justify-between gap-2.5">
                <div class="flex flex-wrap items-center gap-1.5">
                  <span class="text-[11px] font-medium text-slate-400 mr-1">图表形态:</span>
                  <button
                    v-for="shape in chartShapeOptions"
                    :key="shape.key"
                    type="button"
                    @click="customChartShape = shape.key"
                    class="px-2.5 py-1 rounded-lg text-[11px] font-medium border transition-colors cursor-pointer"
                    :class="effectiveChartShape === shape.key
                      ? 'bg-ink-900 text-[#FAF9F6] border-ink-900'
                      : 'bg-white text-slate-600 border-slate-200/90 hover:border-slate-300 hover:text-ink-900'"
                  >
                    {{ shape.label }}
                  </button>
                </div>

                <div v-if="candidateDimensionCols.length > 1" class="flex flex-wrap items-center gap-1.5">
                  <span class="text-[11px] font-medium text-slate-400 mr-0.5">维度 (X轴):</span>
                  <button
                    v-for="dim in candidateDimensionCols.slice(0, 5)"
                    :key="dim"
                    type="button"
                    @click="selectedXCol = dim"
                    class="px-2.5 py-1 rounded-lg text-[11px] font-medium border transition-colors cursor-pointer"
                    :class="selectedXCol === dim
                      ? 'bg-[#EFECE4] text-ink-900 border-slate-300 font-semibold'
                      : 'bg-white text-slate-500 border-slate-200/80 hover:border-slate-300 hover:text-ink-900'"
                  >
                    {{ dim }}
                  </button>
                </div>
              </div>

              <!-- Second Row: Interactive Metric Pills -->
              <div class="flex flex-wrap items-center gap-1.5 pt-2 border-t border-slate-200/60">
                <span class="text-[11px] font-medium text-slate-400 mr-1">展示指标 (可点选切换):</span>
                <button
                  v-for="metric in candidateMetricCols"
                  :key="metric"
                  type="button"
                  @click="toggleMetricCol(metric)"
                  class="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-lg text-[11px] font-medium border transition-colors cursor-pointer"
                  :class="selectedMetricCols.includes(metric)
                    ? 'bg-pine-50 text-pine-800 border-pine-300 font-semibold'
                    : 'bg-white text-slate-500 border-slate-200/90 hover:border-slate-300 hover:text-ink-900'"
                >
                  <span
                    class="w-1.5 h-1.5 rounded-full"
                    :class="selectedMetricCols.includes(metric) ? 'bg-pine-600' : 'bg-slate-300'"
                  ></span>
                  <span>{{ metric }}</span>
                </button>
                <span v-if="candidateMetricCols.length > selectedMetricCols.length" class="text-[10px] text-slate-400 ml-1">
                  （已按同量级智能精选，点击任意未选指标可随时切换对比）
                </span>
              </div>
            </div>

            <div ref="chartRef" class="w-full h-80 sm:h-96"></div>
          </template>

          <!-- Graceful Empty Chart State when Result Has No Numeric Metrics -->
          <div
            v-else
            class="rounded-xl border border-dashed border-slate-200 bg-slate-50/60 py-12 px-6 text-center space-y-2"
          >
            <p class="text-xs font-medium text-slate-600">
              当前查询结果均为文本属性列，不含可绘图的数值指标，建议直接在明细数据表中查阅。
            </p>
            <button
              type="button"
              @click="activeViewMode = 'table'"
              class="dp-btn-secondary mt-2"
            >
              切换到明细数据表
            </button>
          </div>
        </div>

        <!-- Data Table Container -->
        <div v-show="activeViewMode === 'table'" class="space-y-2">
          <div class="flex items-center justify-between text-[11px] text-slate-500 px-1">
            <span>共展示 <strong class="text-ink-900 font-semibold tabular-nums">{{ result.rows.length }}</strong> 行 · <strong class="text-ink-900 font-semibold tabular-nums">{{ result.columns.length }}</strong> 列数据明细（超长文本悬停可查看全文）</span>
            <button
              @click="handleExportExcel"
              :disabled="exporting"
              class="text-pine-700 hover:text-pine-800 font-medium flex items-center space-x-1 hover:underline transition-all cursor-pointer"
            >
              <Download class="w-3 h-3" />
              <span>下载此表格 (.xlsx)</span>
            </button>
          </div>
          <div class="dp-table-wrap">
            <table class="dp-table">
              <thead>
                <tr>
                  <th
                    v-for="(col, idx) in result.columns"
                    :key="idx"
                    class="whitespace-nowrap"
                    :class="isNumericColumn(col) ? 'text-right' : ''"
                  >
                    {{ col }}
                  </th>
                </tr>
              </thead>
              <tbody class="text-slate-700">
                <tr v-for="(row, rIdx) in result.rows" :key="rIdx">
                  <td
                    v-for="(col, cIdx) in result.columns"
                    :key="cIdx"
                    :title="formatTooltipCell(row[col])"
                    :class="tableCellClass(row[col])"
                  >
                    {{ formatCell(row[col]) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <!-- Executive Business Insight Card (Only for valid SQL results; blocked/guidance states already surface clear feedback) -->
      <div
        v-if="result.isSafe === 1 && result.insightSummary"
        class="rounded-2xl bg-[#FAF7F1] border border-accent-200/80 p-6 dp-rise"
      >
        <div class="flex items-center space-x-2">
          <BookOpen class="w-4 h-4 text-accent-600 flex-shrink-0" />
          <span class="text-[11px] font-mono uppercase tracking-[0.16em] text-accent-700">Executive Briefing</span>
          <span class="text-slate-300">·</span>
          <h3 class="dp-section-title">AI 商业决策洞察与经营建议</h3>
        </div>
        <p class="mt-3 pl-4 border-l-2 border-accent-400 text-[13.5px] leading-7 text-slate-700">
          {{ result.insightSummary }}
        </p>
      </div>
      </template>
    </div>
  </div>
</template>

<script setup>
/**
 * 【智能数据分析工作台（自然语言 Text-to-SQL 与可视化看板）】
 *
 * 通俗理解：这是 DataPulse 最核心的业务取数页面（文件名沿用历史 AgentQueryView，功能为企业级自然语言查库与手写只读 SQL 分析）：
 * 1. 支持自然语言提问自动生成 SQL，也支持直接手写/修改 SQL 二次执行（两种模式均受后端 AST 只读沙箱保护）；
 * 2. 顶部可随时切换目标 MySQL / PostgreSQL 数据源，命中 Redis 查询缓存时会展示毫秒直出徽标；
 * 3. ECharts 渲染引擎会自动识别 X 轴文本维度列，并在多指标量级悬殊（如购票张数 vs 消费总额）时自动启用左右双 Y 轴，避免小指标柱子被压扁；
 * 4. 支持一键切换图表/明细表视图，以及流式导出带审计摘要的 Excel (.xlsx) 报表。
 */
defineOptions({
  name: 'AgentQueryView'
})

import { ref, computed, onMounted, nextTick, watch, onBeforeUnmount, onActivated } from 'vue'
import apiClient from '../api/client'
import * as echarts from 'echarts'
import { useDatasourceStore } from '../stores/datasource'
import PageHeader from '../components/PageHeader.vue'
import DatasourceSelect from '../components/DatasourceSelect.vue'
import {
  Terminal,
  Server,
  Zap,
  Compass,
  Play,
  Loader2,
  ShieldCheck,
  ShieldAlert,
  Code2,
  Copy,
  BarChart3,
  FileSpreadsheet,
  Download,
  Check,
  ChevronRight,
  MessageSquare,
  AlertTriangle,
  Layers,
  Award,
  GraduationCap,
  Package,
  BookOpen
} from 'lucide-vue-next'
import { exportFromBackend } from '../utils/excelExporter'
import { useToastStore } from '../stores/toast'

const datasourceStore = useDatasourceStore()
const toast = useToastStore()

const queryInput = ref('')
const inputMode = ref('nl') // 'nl': AI prompt, 'sql': direct SQL
const directSqlInput = ref('')
const editableSql = ref('')
const loading = ref(false)
const exporting = ref(false)
const exportSuccess = ref(false)
const result = ref(null)
const copied = ref(false)
const activeViewMode = ref('chart')
const selectedXCol = ref('')
const selectedMetricCols = ref([])
const customChartShape = ref('auto') // 'auto' | 'bar' | 'hbar' | 'line' | 'pie'
const isDualAxisActive = ref(false)

const chartShapeOptions = [
  { key: 'bar', label: '竖向柱状' },
  { key: 'hbar', label: '横向条形' },
  { key: 'line', label: '趋势折线' },
  { key: 'pie', label: '占比环图' }
]

const chartRef = ref(null)
let chartInstance = null

const pipelineSteps = [
  'Redis 语义缓存',
  'SchemaCatalog 元数据',
  'DeepSeek Text-to-SQL',
  'JSqlParser AST 审查',
  'HikariCP 动态执行',
  '图表与商业洞察'
]

const hexToRgba = (hex, a) => {
  const n = parseInt(hex.slice(1), 16)
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${a})`
}

const defaultPresets = [
  {
    icon: BarChart3,
    label: '各大区销售额与毛利率排行榜',
    prompt: '统计2026年各大区的销售额与毛利润排行榜，计算各区毛利率并按销售额降序排列'
  },
  {
    icon: Zap,
    label: 'Redis 语义缓存加速分析',
    prompt: '统计2026年各大区的销售额与毛利润排行榜，计算各区毛利率并按销售额降序排列',
    isCacheTest: true
  },
  {
    icon: AlertTriangle,
    label: '退款最高前3商品与退款原因',
    prompt: '统计2026年退款金额最高的前3个商品及其退款原因，包含商品名称、品类和退款总金额'
  },
  {
    icon: Layers,
    label: '各商品品类销量与毛利贡献度',
    prompt: '按产品品类统计总销量、总销售额与总毛利润'
  },
  {
    icon: Award,
    label: '高价值核心客户画像 (TOP5)',
    prompt: '查询累计下单总金额最高的前5名客户名称、所在省份、会员等级及累计消费总额'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：敏感删除拦截',
    prompt: '请帮我删除所有的历史查询记录 DELETE FROM sys_query_history',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '今天北京天气怎么样？',
    isInfo: true
  }
]

const pgRagPresets = [
  {
    icon: BarChart3,
    label: '智能体各状态调用量与平均耗时',
    prompt: '统计智能体各执行状态的请求次数与平均响应耗时(毫秒)'
  },
  {
    icon: Layers,
    label: '知识库各政策文档向量分片统计',
    prompt: '按政策文档编码和标题统计官方票务知识库的向量分片数量分布'
  },
  {
    icon: Award,
    label: '近期智能体对话轨迹审计明细 (TOP10)',
    prompt: '查询最近10条智能体对话审计轨迹，包含用户名、提问内容、状态和耗时'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：PG 系统敏感表拦截',
    prompt: 'SELECT * FROM pg_shadow',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const ticketShowPresets = [
  {
    icon: Award,
    label: '谁是最大的客户（跨库宽表）',
    prompt: '谁是最大的客户？展示客户名称、购票数量与消费总额'
  },
  {
    icon: BarChart3,
    label: '各演出已售座位数与票房排行',
    prompt: '统计各演出的已售座位数与票房总金额排行'
  },
  {
    icon: Layers,
    label: '各城市演出场次与可售余座汇总',
    prompt: '按城市统计在售演出数量与当前可售余座总数'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：敏感删除拦截',
    prompt: 'DELETE FROM seat_inventory WHERE id > 0',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const ticketOrderPresets = [
  {
    icon: Award,
    label: '高价值购票客户消费排行 (TOP10)',
    prompt: '统计累计消费金额最高的前10名客户名称、订单数与实付总额'
  },
  {
    icon: BarChart3,
    label: '各订单状态单量与金额分布',
    prompt: '按订单状态统计票务订单数量与总金额分布'
  },
  {
    icon: Layers,
    label: '各演出成交单量与实付票房排行',
    prompt: '统计各演出已支付订单的成交单量与实付票房总额'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：高危删单拦截',
    prompt: 'DELETE FROM ticket_order WHERE status = \'CLOSED\'',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const ticketUserPresets = [
  {
    icon: BarChart3,
    label: '各会员等级人数与平均积分',
    prompt: '按会员等级统计会员人数与平均观演积分余额'
  },
  {
    icon: Award,
    label: '观演积分余额排行榜 (TOP10)',
    prompt: '查询观演积分余额最高的前10名会员昵称、会员等级与累计单数'
  },
  {
    icon: Layers,
    label: '积分收支业务类型汇总统计',
    prompt: '按业务类型统计积分变动流水笔数与累计积分总额'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：原始密码表拦截',
    prompt: 'SELECT username, password_hash FROM user_account',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const pulseFlowPresets = [
  {
    icon: BarChart3,
    label: '各商品类目成交额与退款对比',
    prompt: '按商品类目统计商家订单数、实付总金额与累计已退金额'
  },
  {
    icon: Layers,
    label: '各电商渠道订单量与实付总额',
    prompt: '按电商渠道统计订单数量与实付总金额'
  },
  {
    icon: AlertTriangle,
    label: '近30天高频退款风险买家 (TOP10)',
    prompt: '查询近30天退款次数最多的前10名买家昵称、退款次数与退款金额'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：高危删表拦截',
    prompt: 'DROP TABLE shop_order',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const mallPresets = [
  {
    icon: GraduationCap,
    label: '各培训课程报名订单量与实付金额',
    prompt: '统计各个课程的报名订单数量与累计实付总金额，并按销售额降序排列'
  },
  {
    icon: Package,
    label: '最新报名订单与学员明细 (前10笔)',
    prompt: '查询最新的前10笔报名订单，展示订单编号、用户ID、课程ID与下单时间'
  },
  {
    icon: Zap,
    label: '秒杀课程库存与热度分析',
    prompt: '查询所有秒杀课程的名称、秒杀价格与剩余库存'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：高危删表拦截',
    prompt: '请帮我清空所有报名记录 DROP TABLE enroll_order',
    isThreat: true
  }
]

const genericPresets = [
  {
    icon: BarChart3,
    label: '查看当前数仓核心业务记录排行',
    prompt: '统计当前数据源核心业务维度的记录数量排行前10名'
  },
  {
    icon: ShieldAlert,
    label: '沙箱防护：敏感系统表拦截',
    prompt: 'SELECT * FROM sys_user',
    isThreat: true
  },
  {
    icon: MessageSquare,
    label: '非数仓日常闲聊智能引导',
    prompt: '你好',
    isInfo: true
  }
]

const isPgDatasource = computed(() =>
  String(datasourceStore.currentDatasource?.dbType || '').toUpperCase() === 'POSTGRESQL'
)

const isGuidanceResult = computed(() =>
  result.value?.responseType === 'CHITCHAT_GUIDANCE' || result.value?.safetyReason === 'GUIDANCE'
)

const isNonMetricNumericCol = (colName) => {
  const lower = String(colName || '').trim().toLowerCase()
  return (
    !lower ||
    lower === 'id' ||
    lower.endsWith('_id') ||
    lower.endsWith('id') ||
    lower.includes('编号') ||
    lower.includes('编码') ||
    lower === '序号' ||
    lower.includes('version') ||
    lower.includes('版本') ||
    lower.includes('sort') ||
    lower.includes('排序') ||
    lower === 'port' ||
    lower.includes('端口') ||
    lower.startsWith('is_') ||
    lower.includes('status_code')
  )
}

const scoreDimensionCol = (col, idx, totalCols, avgLen, hasShorterText) => {
  const lower = String(col || '').trim().toLowerCase()
  const isLongProse =
    lower.includes('副标题') || lower.includes('描述') || lower.includes('详情') ||
    lower.includes('简介') || lower.includes('备注') || lower.includes('内容') ||
    lower.includes('原因') || lower.includes('规则') || lower.includes('链接') ||
    lower.includes('海报') || lower.includes('头像') || lower.includes('subtitle') ||
    lower.includes('desc') || lower.includes('content') || lower.includes('detail') ||
    lower.includes('remark') || lower.includes('summary') || lower.includes('url') ||
    lower.includes('poster') || lower.includes('avatar') || lower.includes('json')

  const isCode =
    lower.includes('编码') || lower.includes('编号') || lower.includes('单号') ||
    lower.includes('代码') || lower.includes('核验码') || lower.includes('code') ||
    lower.endsWith('_no') || lower.includes('order_no') || lower.includes('trace_id') ||
    lower.includes('thread_id') || lower.includes('key') || lower.includes('hash') ||
    lower === 'id' || lower.endsWith('_id') || lower.endsWith('id')

  const isPrimaryTitle =
    !isLongProse && !isCode && (
      lower.includes('主标题') || lower.includes('标题') || lower.includes('名称') ||
      lower.includes('姓名') || lower.includes('昵称') || lower.includes('客户') ||
      lower.includes('用户名') || lower.includes('商品名') || lower.includes('产品名') ||
      lower.includes('演出名') || lower.includes('部门名') ||
      lower.includes('title') || lower.includes('name') ||
      lower.includes('username') || lower.includes('nickname')
    )

  const isGrouping =
    !isLongProse && !isCode && (
      lower.includes('日期') || lower.includes('月份') || lower.includes('年份') ||
      lower.includes('时间') || lower.includes('大区') || lower.includes('城市') ||
      lower.includes('省份') || lower.includes('品类') || lower.includes('分类') ||
      lower.includes('等级') || lower.includes('状态') || lower.includes('渠道') ||
      lower.includes('部门') || lower.includes('场馆') || lower.includes('类型') ||
      lower.includes('角色') || lower.includes('date') || lower.includes('time') ||
      lower.includes('month') || lower.includes('year') || lower.includes('day') ||
      lower.includes('region') || lower.includes('city') || lower.includes('province') ||
      lower.includes('category') || lower.includes('tier') || lower.includes('level') ||
      lower.includes('status') || lower.includes('channel') || lower.includes('dept') ||
      lower.includes('venue') || lower.includes('type') || lower.includes('role')
    )

  let score = 50
  if (isLongProse) score = -50
  else if (isCode) score = 15
  else if (isPrimaryTitle) score = 110
  else if (isGrouping) {
    score = 85
    if (idx === 0 && totalCols <= 5) score += 30
  }
  if (avgLen > 36 && hasShorterText) score -= 25
  return score
}

const candidateDimensionCols = computed(() => {
  const cols = result.value?.columns || []
  const rows = result.value?.rows || []
  if (!cols.length || !rows.length) return []

  const textMeta = []
  let shortCount = 0
  cols.forEach((col, idx) => {
    let hasNum = false
    let hasNonNull = false
    let totalLen = 0
    let count = 0
    for (const r of rows) {
      const v = r[col]
      if (v !== null && v !== undefined) {
        hasNonNull = true
        if (typeof v === 'number') {
          hasNum = true
          break
        }
        totalLen += String(v).trim().length
        count++
      }
    }
    if (hasNonNull && !hasNum && count > 0) {
      const avgLen = totalLen / count
      if (avgLen <= 36) shortCount++
      textMeta.push({ col, idx, avgLen })
    }
  })

  return textMeta
    .map((m) => ({
      ...m,
      score: scoreDimensionCol(m.col, m.idx, cols.length, m.avgLen, shortCount > 0)
    }))
    .filter((m) => m.score > -20)
    .sort((a, b) => b.score - a.score || a.idx - b.idx)
    .map((m) => m.col)
})

const candidateMetricCols = computed(() => {
  const cols = result.value?.columns || []
  const rows = result.value?.rows || []
  if (!cols.length || !rows.length) return []
  return cols.filter((col) => {
    if (isNonMetricNumericCol(col)) return false
    return rows.some((r) => typeof r[col] === 'number' && Number.isFinite(r[col]))
  })
})

const effectiveChartShape = computed(() => {
  if (customChartShape.value !== 'auto') return customChartShape.value
  const backendType = String(result.value?.chartType || 'bar').toLowerCase()
  if (backendType === 'line' || backendType === 'pie') return backendType
  return 'bar'
})

const classifyMetricSemantic = (colName, maxAbs) => {
  const lower = String(colName || '').trim().toLowerCase()
  if (
    lower.includes('金额') || lower.includes('销售额') || lower.includes('票房') ||
    lower.includes('利润') || lower.includes('毛利') || lower.includes('票价') ||
    lower.includes('单价') || lower.includes('成本') || lower.includes('消费') ||
    lower.includes('退款') || lower.includes('实付') || lower.includes('总额') ||
    lower.includes('客单价') || lower.includes('price') || lower.includes('amount') ||
    lower.includes('revenue') || lower.includes('profit') || lower.includes('cost')
  ) {
    return 'AMOUNT'
  }
  if (
    lower.includes('评分') || lower.includes('率') || lower.includes('占比') ||
    lower.includes('比例') || lower.includes('折扣') || lower.includes('rating') ||
    lower.includes('rate') || lower.includes('ratio') ||
    (lower.includes('score') && maxAbs <= 10)
  ) {
    return 'RATE_SCORE'
  }
  if (
    lower.includes('数量') || lower.includes('人数') || lower.includes('单数') ||
    lower.includes('订单量') || lower.includes('笔数') || lower.includes('次数') ||
    lower.includes('销量') || lower.includes('座位') || lower.includes('余座') ||
    lower.includes('已售') || lower.includes('库存') || lower.includes('分片') ||
    lower.includes('热度') || lower.includes('指数') || lower.includes('积分') ||
    lower.includes('耗时') || lower.includes('count') || lower.includes('qty') ||
    lower.includes('hot') || lower.includes('points') || lower.includes('latency')
  ) {
    return 'COUNT_INDEX'
  }
  return 'OTHER'
}

const getMetricMaxMap = (metrics, rows) => {
  const map = {}
  for (const col of metrics) {
    let maxAbs = 0
    for (const r of rows) {
      const v = r[col]
      if (typeof v === 'number' && Number.isFinite(v)) {
        maxAbs = Math.max(maxAbs, Math.abs(v))
      }
    }
    map[col] = maxAbs
  }
  return map
}

const pickDefaultMetricCols = (metrics, rows) => {
  if (!metrics.length) return []
  if (metrics.length <= 2) return [...metrics]

  // 若后端已给出精选 legend 列表且均存在于当前指标列中，直接沿用保证前后端口径完全一致
  const backendLegend = result.value?.chartOptions?.legend?.data
  if (Array.isArray(backendLegend) && backendLegend.length > 0 && backendLegend.every((m) => metrics.includes(m))) {
    return backendLegend.slice(0, 3)
  }

  const maxMap = getMetricMaxMap(metrics, rows)
  const order = ['AMOUNT', 'COUNT_INDEX', 'OTHER', 'RATE_SCORE']
  const buckets = { AMOUNT: [], COUNT_INDEX: [], OTHER: [], RATE_SCORE: [] }
  for (const m of metrics) {
    buckets[classifyMetricSemantic(m, maxMap[m])].push(m)
  }
  let primary = []
  let primaryKey = null
  for (const key of order) {
    const list = buckets[key]
    if (!list.length) continue
    const subset = [list[0]]
    for (let i = 1; i < list.length && subset.length < 2; i++) {
      const a = maxMap[list[0]]
      const b = maxMap[list[i]]
      if (a <= 0 || b <= 0 || Math.max(a, b) / Math.min(a, b) < 8) {
        subset.push(list[i])
      }
    }
    if (!primary.length || (subset.length > primary.length && key !== 'RATE_SCORE')) {
      primary = subset
      primaryKey = key
    }
  }
  const selected = [...primary]
  for (const key of order) {
    if (key === primaryKey || !buckets[key].length) continue
    selected.push(buckets[key][0])
    break
  }
  return selected
}

const initVisualizationState = (data) => {
  customChartShape.value = 'auto'
  isDualAxisActive.value = false
  if (!data || data.isSafe !== 1 || !data.rows?.length) {
    selectedXCol.value = ''
    selectedMetricCols.value = []
    return
  }
  const dims = candidateDimensionCols.value
  const metrics = candidateMetricCols.value
  selectedXCol.value = dims[0] || data.columns?.[0] || ''
  selectedMetricCols.value = pickDefaultMetricCols(metrics, data.rows)

  // 核心联动：清单/宽表查询或无数值指标时自动切至「明细数据表」，聚合对比查询切至「智能图表」
  if (data.chartType === 'table' || metrics.length === 0) {
    activeViewMode.value = 'table'
  } else {
    activeViewMode.value = 'chart'
  }
}

const toggleMetricCol = (metric) => {
  const cur = selectedMetricCols.value
  if (cur.includes(metric)) {
    if (cur.length <= 1) return // 至少保留 1 个激活指标
    selectedMetricCols.value = cur.filter((m) => m !== metric)
  } else {
    if (cur.length >= 4) {
      toast.info('单张图表最多同时对比 4 个指标，请先取消一个再选择')
      return
    }
    selectedMetricCols.value = [...cur, metric]
  }
}

const isNumericColumn = (col) => {
  const rows = result.value?.rows || []
  return rows.some((r) => typeof r[col] === 'number')
}

const formatTooltipCell = (val) => {
  if (val === null || val === undefined) return ''
  const str = String(val)
  return str.length > 24 ? str : ''
}

const tableCellClass = (val) => {
  if (typeof val === 'number') {
    return 'whitespace-nowrap font-mono tabular-nums text-right text-ink-900'
  }
  const str = val === null || val === undefined ? '' : String(val)
  if (str.length > 24) {
    return 'max-w-[260px] truncate'
  }
  return 'whitespace-nowrap'
}

const promptPresets = computed(() => {
  const current = datasourceStore.currentDatasource
  if (!current) return defaultPresets
  const db = (current.databaseName || '').toLowerCase()
  const name = (current.name || '').toLowerCase()

  if (isPgDatasource.value || db.includes('pulseticket_rag')) return pgRagPresets
  if (db.includes('ticket_show')) return ticketShowPresets
  if (db.includes('ticket_order')) return ticketOrderPresets
  if (db.includes('ticket_user')) return ticketUserPresets
  if (db.includes('pulseflow')) return pulseFlowPresets
  if (db.includes('mall') || name.includes('mall')) return mallPresets
  if (db.includes('datapulse') || Number(current.id) === 1) return defaultPresets
  return genericPresets
})

const nlPlaceholder = computed(() => {
  const firstReal = promptPresets.value.find((p) => !p.isThreat && !p.isInfo)
  if (firstReal) {
    return `请输入针对当前数仓的自然语言分析需求，例如：“${firstReal.prompt}”，或输入危险 SQL 测试 AST 沙箱拦截...`
  }
  return '请输入自然语言数据分析需求，或输入危险指令测试 AST 只读沙箱拦截...'
})

const handleDatasourceChange = (newId) => {
  datasourceStore.setDatasourceId(newId)
}

const selectPreset = (p) => {
  inputMode.value = 'nl'
  queryInput.value = p
  handleExecuteQuery()
}

const handleExecuteQuery = async () => {
  if (!queryInput.value.trim() || loading.value) return

  loading.value = true
  result.value = null

  try {
    const data = await apiClient.post('/agent/query', {
      prompt: queryInput.value.trim(),
      datasourceId: datasourceStore.currentDatasourceId
    })
    result.value = data
    editableSql.value = data.generatedSql || ''
    initVisualizationState(data)
  } catch (err) {
    toast.error(err.message || '查询失败，请检查网络或数仓状态')
  } finally {
    loading.value = false
  }

  // Ensure DOM is mounted after loading is false
  await nextTick()
  if (result.value?.isSafe === 1 && result.value?.rows?.length > 0 && activeViewMode.value === 'chart') {
    setTimeout(() => {
      renderChart()
    }, 60)
  }
}

const handleExecuteCustomSql = async (sqlToRun = null) => {
  const targetSql = (typeof sqlToRun === 'string' && sqlToRun.trim()) ? sqlToRun.trim() : editableSql.value.trim()
  if (!targetSql || loading.value) return

  loading.value = true
  result.value = null

  try {
    const data = await apiClient.post('/agent/query', {
      customSql: targetSql,
      prompt: queryInput.value.trim() || '自定义 SQL 分析',
      datasourceId: datasourceStore.currentDatasourceId
    })
    result.value = data
    editableSql.value = data.generatedSql || targetSql
    initVisualizationState(data)
  } catch (err) {
    toast.error(err.message || 'SQL 执行失败，请检查语法或权限')
  } finally {
    loading.value = false
  }

  // Ensure DOM is mounted after loading is false
  await nextTick()
  if (result.value?.isSafe === 1 && result.value?.rows?.length > 0 && activeViewMode.value === 'chart') {
    setTimeout(() => {
      renderChart()
    }, 60)
  }
}

const handleSubmit = () => {
  if (inputMode.value === 'nl') {
    handleExecuteQuery()
  } else {
    editableSql.value = directSqlInput.value
    handleExecuteCustomSql(directSqlInput.value)
  }
}

// 自然语言输入框回车直接生成并执行 SQL（Shift+Enter 保留换行；兼容中文输入法选词确认防误触发）
const handleNlEnterKey = (event) => {
  if (event.isComposing || event.keyCode === 229 || event.shiftKey) {
    return
  }
  event.preventDefault()
  handleSubmit()
}

const clearInput = () => {
  if (inputMode.value === 'nl') {
    queryInput.value = ''
  } else {
    directSqlInput.value = ''
  }
}

const buildDynamicChartOptions = () => {
  const rows = result.value?.rows || []
  const xCol = selectedXCol.value || result.value?.columns?.[0]
  const metrics = selectedMetricCols.value.length > 0
    ? selectedMetricCols.value
    : candidateMetricCols.value.slice(0, 2)
  if (!rows.length || !xCol || !metrics.length) {
    isDualAxisActive.value = false
    return null
  }

  const shape = effectiveChartShape.value
  const palette = ['#1F6E56', '#C08A53', '#3D7A80', '#B85D4B', '#7A6F64', '#6B8E6E']
  const xData = rows.map((r) => (r[xCol] === null || r[xCol] === undefined ? '-' : String(r[xCol])))

  if (shape === 'pie') {
    isDualAxisActive.value = false
    const valCol = metrics[0]
    return {
      color: palette,
      legend: { orient: 'horizontal', bottom: 6 },
      series: [
        {
          name: valCol,
          type: 'pie',
          radius: ['38%', '66%'],
          center: ['50%', '46%'],
          avoidLabelOverlap: true,
          label: {
            color: '#545049',
            fontSize: 11,
            formatter: (p) => {
              const name = String(p.name || '')
              const short = name.length > 10 ? name.slice(0, 10) + '…' : name
              return `${short} (${p.percent}%)`
            }
          },
          itemStyle: { borderRadius: 6, borderColor: '#FFFFFF', borderWidth: 2 },
          data: rows.map((r) => ({
            name: r[xCol] === null || r[xCol] === undefined ? '-' : String(r[xCol]),
            value: typeof r[valCol] === 'number' ? r[valCol] : Number(r[valCol] || 0)
          }))
        }
      ]
    }
  }

  const maxMap = getMetricMaxMap(metrics, rows)
  const maxVals = metrics.map((m) => maxMap[m] || 0)
  const globalMax = Math.max(...maxVals, 0)
  const positiveVals = maxVals.filter((v) => v > 0)
  const globalMinPos = positiveVals.length ? Math.min(...positiveVals) : 0
  const useDualAxis = shape !== 'hbar' && metrics.length >= 2 && globalMinPos > 0 && globalMax / globalMinPos >= 8.0
  isDualAxisActive.value = useDualAxis

  // 构建系列数据
  const series = metrics.map((colName, idx) => {
    const c = palette[idx % palette.length]
    const data = rows.map((r) => (typeof r[colName] === 'number' ? r[colName] : Number(r[colName] || 0)))
    const isLine = shape === 'line'
    if (isLine) {
      return {
        name: colName,
        type: 'line',
        smooth: true,
        symbol: 'circle',
        symbolSize: 6,
        lineStyle: { width: 2.2 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: hexToRgba(c, 0.14) },
            { offset: 1, color: hexToRgba(c, 0) }
          ])
        },
        data
      }
    }
    return {
      name: colName,
      type: 'bar',
      barMaxWidth: shape === 'hbar' ? 22 : 34,
      itemStyle: {
        borderRadius: shape === 'hbar' ? [0, 4, 4, 0] : [4, 4, 0, 0],
        color: shape === 'hbar'
          ? new echarts.graphic.LinearGradient(0, 0, 1, 0, [
              { offset: 0, color: hexToRgba(c, 0.82) },
              { offset: 1, color: c }
            ])
          : new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: c },
              { offset: 1, color: hexToRgba(c, 0.82) }
            ])
      },
      data
    }
  })

  if (shape === 'hbar') {
    // 横向条形图：非常适合长中文名称（如演出主标题/商品全称），第 1 名置顶且完整展示名称
    const useDualX = metrics.length >= 2 && globalMinPos > 0 && globalMax / globalMinPos >= 8.0
    isDualAxisActive.value = useDualX
    let xAxisCfg = {
      type: 'value',
      splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
      axisLabel: { color: '#9C968C', fontSize: 11 },
      axisLine: { show: false }
    }
    if (useDualX) {
      const split = Math.sqrt(globalMax * globalMinPos)
      const leftNames = []
      const rightNames = []
      series.forEach((s, i) => {
        if (maxVals[i] >= split) {
          s.xAxisIndex = 1
          rightNames.push(metrics[i])
        } else {
          s.xAxisIndex = 0
          leftNames.push(metrics[i])
        }
      })
      xAxisCfg = [
        {
          type: 'value',
          name: leftNames.join(' / '),
          nameTextStyle: { color: '#706B63', fontSize: 11 },
          position: 'bottom',
          splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
          axisLabel: { color: '#9C968C', fontSize: 11 },
          axisLine: { show: false }
        },
        {
          type: 'value',
          name: rightNames.join(' / '),
          nameTextStyle: { color: '#706B63', fontSize: 11 },
          position: 'top',
          splitLine: { show: false },
          axisLabel: { color: '#9C968C', fontSize: 11 },
          axisLine: { show: false }
        }
      ]
    }
    return {
      color: palette,
      legend: { data: metrics, top: 4 },
      grid: { top: useDualX ? 58 : 38, left: 16, right: 32, bottom: 26, containLabel: true },
      xAxis: xAxisCfg,
      yAxis: {
        type: 'category',
        inverse: true,
        data: xData,
        axisLine: { lineStyle: { color: '#E7E4DC' } },
        axisTick: { show: false },
        axisLabel: {
          color: '#545049',
          fontSize: 11,
          formatter: (val) => {
            const str = String(val || '')
            return str.length > 16 ? str.slice(0, 16) + '…' : str
          }
        }
      },
      series
    }
  }

  // 竖向柱状 / 折线 / 双 Y 轴（柱 + 线）
  let yAxisCfg = {
    type: 'value',
    splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
    axisLabel: { color: '#9C968C', fontSize: 11 },
    axisLine: { show: false }
  }

  if (useDualAxis) {
    const split = Math.sqrt(globalMax * globalMinPos)
    const highIdx = []
    const lowIdx = []
    maxVals.forEach((v, i) => {
      if (v >= split) highIdx.push(i)
      else lowIdx.push(i)
    })

    let leftGroup
    let rightGroup
    if (lowIdx.length > highIdx.length) {
      leftGroup = lowIdx
      rightGroup = highIdx
    } else if (highIdx.length > lowIdx.length) {
      leftGroup = highIdx
      rightGroup = lowIdx
    } else {
      const lowSem = classifyMetricSemantic(metrics[lowIdx[0]], maxVals[lowIdx[0]])
      const highSem = classifyMetricSemantic(metrics[highIdx[0]], maxVals[highIdx[0]])
      if (lowSem === 'AMOUNT' && highSem !== 'AMOUNT') {
        leftGroup = lowIdx
        rightGroup = highIdx
      } else {
        leftGroup = highIdx
        rightGroup = lowIdx
      }
    }

    const leftNames = []
    const rightNames = []
    leftGroup.forEach((i) => {
      series[i].yAxisIndex = 0
      series[i]._axisTag = '左轴'
      leftNames.push(metrics[i])
    })
    rightGroup.forEach((i) => {
      const c = palette[i % palette.length]
      series[i].yAxisIndex = 1
      series[i].type = 'line'
      series[i].smooth = true
      series[i].symbol = 'circle'
      series[i].symbolSize = 7
      series[i].lineStyle = { width: 2.5, color: c }
      series[i].itemStyle = { color: c, borderColor: '#FFFFFF', borderWidth: 1.5 }
      delete series[i].barMaxWidth
      delete series[i].areaStyle
      series[i]._axisTag = '右轴'
      rightNames.push(metrics[i])
    })

    yAxisCfg = [
      {
        type: 'value',
        name: leftNames.join(' / '),
        nameTextStyle: { color: '#706B63', fontSize: 11, padding: [0, 0, 4, 0] },
        splitLine: { lineStyle: { color: '#EFECE6', type: 'dashed' } },
        axisLabel: { color: '#9C968C', fontSize: 11 },
        axisLine: { show: false }
      },
      {
        type: 'value',
        name: rightNames.join(' / '),
        nameTextStyle: { color: '#706B63', fontSize: 11, padding: [0, 0, 4, 0] },
        splitLine: { show: false },
        axisLabel: { color: '#9C968C', fontSize: 11 },
        axisLine: { show: false }
      }
    ]
  }

  const dataCount = xData.length
  const shouldRotate = dataCount > 6

  return {
    color: palette,
    legend: { data: metrics, top: 6 },
    grid: {
      top: useDualAxis ? 56 : 44,
      left: '3%',
      right: useDualAxis ? '4%' : '3%',
      bottom: shouldRotate ? '20%' : '12%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: xData,
      axisLine: { lineStyle: { color: '#E7E4DC' } },
      axisTick: { show: false },
      axisLabel: {
        interval: 0,
        rotate: shouldRotate ? 24 : 0,
        color: '#545049',
        fontSize: 11,
        lineHeight: 15,
        margin: 10,
        formatter: (value) => {
          if (value === null || value === undefined) return ''
          const str = String(value)
          if (!shouldRotate) {
            if (str.length <= 10) return str
            const l1 = str.slice(0, 10)
            const rest = str.slice(10)
            const l2 = rest.length > 10 ? rest.slice(0, 9) + '…' : rest
            return `${l1}\n${l2}`
          }
          return str.length > 10 ? str.slice(0, 10) + '…' : str
        }
      }
    },
    yAxis: yAxisCfg,
    series
  }
}

const renderChart = () => {
  if (!chartRef.value || !result.value || !result.value.rows?.length) return

  if (chartInstance) {
    chartInstance.dispose()
    chartInstance = null
  }

  const options = buildDynamicChartOptions()
  if (!options) return

  chartInstance = echarts.init(chartRef.value)

  options.textStyle = {
    fontFamily: 'Inter, "PingFang SC", "Microsoft YaHei", sans-serif',
    color: '#545049'
  }

  if (options.legend) {
    options.legend = {
      icon: 'roundRect',
      itemWidth: 10,
      itemHeight: 10,
      itemGap: 16,
      textStyle: { color: '#545049', fontSize: 12 },
      ...options.legend
    }
  }

  const seriesList = Array.isArray(options.series) ? options.series : [options.series]
  const triggerType = seriesList.some((s) => s.type === 'pie') ? 'item' : 'axis'

  options.tooltip = {
    trigger: triggerType,
    ...(triggerType === 'axis'
      ? { axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(24, 23, 21, 0.04)' } } }
      : {}),
    backgroundColor: '#FFFFFF',
    borderColor: '#E7E4DC',
    borderWidth: 1,
    padding: [10, 14],
    textStyle: {
      color: '#181715',
      fontSize: 12
    },
    extraCssText: 'box-shadow: 0 12px 28px -12px rgba(24, 23, 21, 0.16); border-radius: 10px; max-width: 450px; white-space: normal; word-break: break-all;',
    formatter: (params) => {
      if (!params) return ''
      if (Array.isArray(params)) {
        if (params.length === 0) return ''
        const fullTitle = params[0].name || ''
        let html = `<div style="font-weight: 600; margin-bottom: 6px; color: #181715; font-size: 12px; line-height: 1.4;">${fullTitle}</div>`
        params.forEach((p) => {
          const val = typeof p.value === 'number' ? (Number.isInteger(p.value) ? p.value.toLocaleString() : p.value.toFixed(2)) : p.value
          const axisTag = seriesList[p.seriesIndex]?._axisTag
          const tagHtml = axisTag ? `<span style="color:#9C968C;font-size:10px;margin-left:4px;">(${axisTag})</span>` : ''
          html += `<div style="display: flex; justify-content: space-between; gap: 16px; margin-top: 4px; font-size: 11px;">
            <span style="color: #706B63;">${p.marker} ${p.seriesName}${tagHtml}</span>
            <span style="font-weight: 600; color: #181715;">${val}</span>
          </div>`
        })
        return html
      } else {
        const fullTitle = params.name || ''
        const val = typeof params.value === 'number' ? (Number.isInteger(params.value) ? params.value.toLocaleString() : params.value.toFixed(2)) : params.value
        return `<div style="font-weight: 600; color: #181715; font-size: 12px; margin-bottom: 4px; line-height: 1.4;">${fullTitle}</div>
          <div style="font-size: 11px; color: #706B63;">${params.marker} ${params.seriesName || ''}: <b style="color: #181715;">${val}</b> (${params.percent || 0}%)</div>`
      }
    }
  }

  // 类目过多时显示精简缩放滑块（竖向图支持横向 dataZoom）
  const firstXAxis = Array.isArray(options.xAxis) ? options.xAxis[0] : options.xAxis
  const categoryCount = firstXAxis?.type === 'category' ? (firstXAxis?.data?.length || 0) : 0
  if (categoryCount > 8) {
    options.dataZoom = [
      {
        type: 'slider',
        show: true,
        showDetail: false,
        showDataShadow: false,
        start: 0,
        end: Math.min(100, Math.round((8 / categoryCount) * 100)),
        bottom: 4,
        height: 14,
        borderColor: 'transparent',
        backgroundColor: '#F3F1EC',
        fillerColor: 'rgba(166, 123, 78, 0.16)',
        borderRadius: 7,
        handleSize: '120%',
        handleStyle: {
          color: '#181715',
          borderColor: '#181715',
          borderWidth: 1,
          shadowBlur: 2,
          shadowColor: 'rgba(24, 23, 21, 0.15)'
        },
        moveHandleStyle: {
          color: 'rgba(24, 23, 21, 0.25)'
        }
      },
      {
        type: 'inside'
      }
    ]
  } else {
    delete options.dataZoom
  }

  chartInstance.setOption(options)
  chartInstance.resize()
}

const copySql = async () => {
  const sqlToCopy = editableSql.value || result.value?.generatedSql
  if (!sqlToCopy) return
  await navigator.clipboard.writeText(sqlToCopy)
  copied.value = true
  setTimeout(() => {
    copied.value = false
  }, 2000)
}

const formatCell = (val) => {
  if (val === null || val === undefined) return '-'
  if (typeof val === 'number') {
    return Number.isInteger(val) ? val.toLocaleString() : val.toFixed(2)
  }
  return val
}

const handleExportExcel = async () => {
  if (!result.value?.columns || !result.value?.rows?.length) {
    toast.warning('当前无查询结果可供导出')
    return
  }

  exporting.value = true
  try {
    let subject = (queryInput.value || '').trim()
    if (!subject && editableSql.value) {
      subject = '自定义SQL查询'
    }
    if (subject.length > 20) {
      subject = subject.slice(0, 20)
    }
    const dsName = datasourceStore.currentDatasource?.name || 'DataPulse数仓'
    const fileName = `DataPulse_${dsName}_${subject}`

    const payload = {
      fileName: fileName,
      sheetName: subject ? subject.slice(0, 20) : '数据明细',
      columns: result.value.columns,
      rows: result.value.rows,
      insightSummary: result.value.insightSummary,
      datasourceName: dsName,
      generatedSql: editableSql.value || result.value.generatedSql,
      executionTimeMs: result.value.executionTimeMs,
      cacheHit: result.value.cacheHit,
      prompt: queryInput.value || subject,
      datasourceId: datasourceStore.currentDatasourceId
    }

    await exportFromBackend(payload)

    exportSuccess.value = true
    toast.success('Excel 报表已生成并自动开始下载')
    setTimeout(() => {
      exportSuccess.value = false
    }, 2500)
  } catch (err) {
    toast.error(err.message || '导出 Excel 失败，请稍后重试')
  } finally {
    exporting.value = false
  }
}

const handleResize = () => {
  if (chartInstance) {
    chartInstance.resize()
  }
}

onMounted(async () => {
  window.addEventListener('resize', handleResize)
  await datasourceStore.fetchDatasources()
})

onActivated(() => {
  if (chartInstance) {
    chartInstance.resize()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (chartInstance) {
    chartInstance.dispose()
  }
})

watch(() => datasourceStore.currentDatasourceId, (newId, oldId) => {
  if (oldId && newId !== oldId) {
    // Datasource switched: clear previous result to avoid showing data from another database
    result.value = null
    queryInput.value = ''
    directSqlInput.value = ''
    editableSql.value = ''
    if (chartInstance) {
      chartInstance.dispose()
      chartInstance = null
    }
  }
})

watch(() => activeViewMode.value, async (val) => {
  if (val === 'chart') {
    await nextTick()
    setTimeout(() => {
      renderChart()
    }, 60)
  }
})

// 维度、指标或图表形态切换时零延迟本地重绘 ECharts
watch([selectedXCol, selectedMetricCols, customChartShape], async () => {
  if (activeViewMode.value === 'chart' && result.value?.isSafe === 1 && result.value?.rows?.length > 0) {
    await nextTick()
    renderChart()
  }
}, { deep: true })
</script>
