<template>
  <div class="relative" ref="containerRef">
    <!-- Trigger Button -->
    <button
      type="button"
      @click="toggleOpen"
      :aria-expanded="isOpen"
      class="group flex items-center justify-between gap-2.5 rounded-xl border bg-white text-left transition-all duration-150 cursor-pointer focus:outline-none"
      :class="[
        isOpen
          ? 'border-ink-900/45 ring-4 ring-ink-900/5 shadow-xs'
          : 'border-slate-200/90 shadow-2xs hover:border-slate-300 hover:bg-slate-50/40',
        variant === 'labeled'
          ? 'px-3.5 py-2 min-w-[230px] sm:min-w-[268px]'
          : variant === 'inline'
            ? 'px-3 py-1.5 min-w-[210px]'
            : 'px-2.5 py-1.5 min-w-[148px] xl:min-w-[178px]'
      ]"
    >
      <!-- Labeled Variant (AgentQueryView PageHeader) -->
      <template v-if="variant === 'labeled'">
        <div class="flex items-center gap-2.5 min-w-0">
          <span
            class="w-7 h-7 rounded-lg border flex items-center justify-center flex-shrink-0 transition-colors"
            :class="isPg(selectedDs)
              ? 'bg-slate-100/90 border-slate-200 text-ink-900'
              : 'bg-pine-50/80 border-pine-200/70 text-pine-700'"
          >
            <Database class="w-3.5 h-3.5" />
          </span>
          <div class="min-w-0">
            <div class="flex items-center gap-1.5 leading-none">
              <span class="text-[10px] font-medium text-slate-400">分析数仓</span>
              <span
                v-if="selectedDs"
                class="rounded px-1.5 py-[1px] text-[9px] font-mono font-semibold uppercase tracking-wide border"
                :class="dbBadgeClass(selectedDs)"
              >
                {{ dbShortLabel(selectedDs) }}
              </span>
            </div>
            <div class="mt-1 flex items-center gap-1.5">
              <span class="text-xs font-semibold text-ink-900 truncate max-w-[168px] sm:max-w-[205px]">
                {{ selectedDs?.name || '选择目标数据源' }}
              </span>
            </div>
          </div>
        </div>
      </template>

      <!-- Inline Variant (SchemaExplorerView) -->
      <template v-else-if="variant === 'inline'">
        <div class="flex items-center gap-2 min-w-0">
          <Server class="w-3.5 h-3.5 text-slate-500 flex-shrink-0" />
          <span class="text-xs text-slate-500 font-medium whitespace-nowrap">当前数仓:</span>
          <span class="text-xs font-semibold text-ink-900 truncate max-w-[165px]">
            {{ selectedDs?.name || '请选择' }}
          </span>
          <span
            v-if="selectedDs"
            class="rounded px-1.5 py-[1px] text-[9px] font-mono font-semibold uppercase border flex-shrink-0"
            :class="dbBadgeClass(selectedDs)"
          >
            {{ dbShortLabel(selectedDs) }}
          </span>
        </div>
      </template>

      <!-- Compact Variant (MainLayout Navbar) -->
      <template v-else>
        <div class="flex items-center gap-1.5 min-w-0">
          <Server class="w-3.5 h-3.5 text-slate-500 flex-shrink-0" />
          <span class="text-xs font-medium text-ink-900 truncate max-w-[104px] xl:max-w-[132px]">
            {{ selectedDs?.name || '数据源' }}
          </span>
        </div>
      </template>

      <ChevronDown
        class="w-3.5 h-3.5 text-slate-400 flex-shrink-0 transition-transform duration-200 group-hover:text-slate-600"
        :class="{ 'rotate-180 text-ink-900': isOpen }"
      />
    </button>

    <!-- Bespoke Atelier Porcelain Dropdown Panel -->
    <transition
      enter-active-class="transition duration-150 ease-out"
      enter-from-class="opacity-0 -translate-y-1 scale-[0.98]"
      leave-active-class="transition duration-100 ease-in"
      leave-to-class="opacity-0 -translate-y-1 scale-[0.98]"
    >
      <div
        v-if="isOpen"
        class="absolute mt-2 w-[316px] sm:w-[344px] rounded-2xl bg-white border border-slate-200/95 shadow-lift py-1.5 z-50 overflow-hidden"
        :class="align === 'right' ? 'right-0 origin-top-right' : 'left-0 origin-top-left'"
      >
        <div class="px-3.5 py-2 border-b border-slate-100 flex items-center justify-between">
          <span class="text-[10px] font-medium uppercase tracking-[0.14em] text-slate-400">
            切换目标分析数据源
          </span>
          <span class="text-[10px] font-mono text-slate-400 tabular-nums">
            {{ datasources.length }} 个已挂载
          </span>
        </div>

        <div class="max-h-72 overflow-y-auto p-1.5 space-y-0.5">
          <button
            v-for="ds in datasources"
            :key="ds.id"
            type="button"
            @click="selectDatasource(ds)"
            class="w-full flex items-center justify-between gap-2.5 px-3 py-2.5 rounded-xl text-left transition-colors cursor-pointer"
            :class="Number(ds.id) === Number(modelValue)
              ? 'bg-[#F5F2EB] ring-1 ring-slate-200/90'
              : 'hover:bg-slate-50/90'"
          >
            <div class="min-w-0 flex-1">
              <div class="flex items-center gap-1.5">
                <span
                  class="w-1.5 h-1.5 rounded-full flex-shrink-0"
                  :class="Number(ds.id) === Number(modelValue) ? 'bg-pine-600' : 'bg-slate-300'"
                ></span>
                <span
                  class="text-xs truncate"
                  :class="Number(ds.id) === Number(modelValue) ? 'font-semibold text-ink-900' : 'font-medium text-slate-700'"
                >
                  {{ ds.name }}
                </span>
                <span
                  v-if="ds.isDefault === 1"
                  class="rounded px-1.5 py-[1px] text-[9px] font-medium bg-accent-50 text-accent-700 border border-accent-200/80 flex-shrink-0"
                >
                  默认
                </span>
              </div>

              <div class="mt-1 pl-3 flex items-center gap-2 text-[11px] font-mono text-slate-400">
                <span
                  class="rounded px-1.5 py-[0.5px] text-[9px] font-semibold uppercase border"
                  :class="dbBadgeClass(ds)"
                >
                  {{ dbShortLabel(ds) }}
                </span>
                <span class="truncate">{{ ds.host }}:{{ ds.port }} / {{ ds.databaseName }}</span>
              </div>
            </div>

            <div
              v-if="Number(ds.id) === Number(modelValue)"
              class="w-5 h-5 rounded-full bg-ink-900 text-[#FAF9F6] flex items-center justify-center flex-shrink-0"
            >
              <Check class="w-3 h-3" :stroke-width="2.5" />
            </div>
          </button>

          <div v-if="!datasources.length" class="py-6 text-center text-xs text-slate-400">
            暂无可用数据源
          </div>
        </div>
      </div>
    </transition>
  </div>
</template>

<script setup>
/**
 * 【暖石纸张风自定义数据源选择器组件（DatasourceSelect）】
 * 替换原生浏览器 `<select>` 下拉框，统一全站 Atelier Porcelain 视觉质感：
 * 展示数据源名称、MySQL/PG 引擎徽标、默认标识与 `host:port / database` 连接摘要，支持点击外部与 ESC 关闭。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Check, ChevronDown, Database, Server } from 'lucide-vue-next'

const props = defineProps({
  modelValue: {
    type: [Number, String],
    default: null
  },
  datasources: {
    type: Array,
    default: () => []
  },
  variant: {
    type: String,
    default: 'labeled' // 'labeled' | 'compact' | 'inline'
  },
  align: {
    type: String,
    default: 'right' // 'left' | 'right'
  }
})

const emit = defineEmits(['update:modelValue', 'change'])

const isOpen = ref(false)
const containerRef = ref(null)

const selectedDs = computed(() =>
  props.datasources.find((ds) => Number(ds.id) === Number(props.modelValue)) || props.datasources[0] || null
)

const isPg = (ds) => ds && String(ds.dbType || '').toUpperCase() === 'POSTGRESQL'

const dbShortLabel = (ds) => (isPg(ds) ? 'PG' : 'MySQL')

const dbBadgeClass = (ds) =>
  isPg(ds)
    ? 'bg-slate-100 text-slate-700 border-slate-200/90'
    : 'bg-pine-50 text-pine-700 border-pine-200/80'

const toggleOpen = () => {
  isOpen.value = !isOpen.value
}

const selectDatasource = (ds) => {
  const id = Number(ds.id)
  isOpen.value = false
  if (id !== Number(props.modelValue)) {
    emit('update:modelValue', id)
    emit('change', id)
  }
}

const handleClickOutside = (event) => {
  if (containerRef.value && !containerRef.value.contains(event.target)) {
    isOpen.value = false
  }
}

const handleKeydown = (event) => {
  if (event.key === 'Escape' && isOpen.value) {
    isOpen.value = false
  }
}

onMounted(() => {
  document.addEventListener('click', handleClickOutside)
  document.addEventListener('keydown', handleKeydown)
})

onBeforeUnmount(() => {
  document.removeEventListener('click', handleClickOutside)
  document.removeEventListener('keydown', handleKeydown)
})
</script>
