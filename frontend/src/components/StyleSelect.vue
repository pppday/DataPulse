<template>
  <div class="relative" ref="containerRef">
    <button
      ref="triggerRef"
      type="button"
      :disabled="disabled"
      @click="toggleOpen"
      class="dp-input py-2 bg-white flex items-center justify-between gap-2 text-left cursor-pointer disabled:cursor-not-allowed"
      :class="{ 'border-ink-900 ring-4 ring-ink-900/5': isOpen }"
    >
      <div class="flex items-center gap-2 min-w-0">
        <span
          v-if="selectedOption?.badge"
          class="rounded px-1.5 py-[1px] text-[9px] font-mono font-semibold uppercase border flex-shrink-0"
          :class="selectedOption.badgeClass || 'bg-slate-100 text-slate-600 border-slate-200'"
        >
          {{ selectedOption.badge }}
        </span>
        <span class="truncate font-medium text-ink-900">
          {{ selectedOption?.label || placeholder }}
        </span>
      </div>
      <ChevronDown
        class="w-3.5 h-3.5 text-slate-400 flex-shrink-0 transition-transform duration-150"
        :class="{ 'rotate-180 text-ink-900': isOpen }"
      />
    </button>

    <Teleport to="body">
      <transition
        enter-active-class="transition duration-150 ease-out"
        enter-from-class="opacity-0 -translate-y-1 scale-[0.98]"
        leave-active-class="transition duration-100 ease-in"
        leave-to-class="opacity-0 -translate-y-1 scale-[0.98]"
      >
        <div
          v-if="isOpen && !disabled"
          ref="panelRef"
          :style="panelStyle"
          class="fixed rounded-xl bg-white border border-slate-200/95 shadow-lift p-1 z-[9999]"
        >
          <button
            v-for="opt in options"
            :key="opt.value"
            type="button"
            @click="selectOption(opt)"
            class="w-full flex items-center justify-between gap-2 px-2.5 py-2 rounded-lg text-left transition-colors cursor-pointer"
            :class="opt.value === modelValue ? 'bg-[#F5F2EB] text-ink-900' : 'text-slate-700 hover:bg-slate-50'"
          >
            <div class="min-w-0">
              <div class="flex items-center gap-1.5">
                <span
                  v-if="opt.badge"
                  class="rounded px-1.5 py-[1px] text-[9px] font-mono font-semibold uppercase border"
                  :class="opt.badgeClass || 'bg-slate-100 text-slate-600 border-slate-200'"
                >
                  {{ opt.badge }}
                </span>
                <span class="text-xs font-medium truncate">{{ opt.label }}</span>
              </div>
              <div v-if="opt.sublabel" class="text-[10px] text-slate-400 mt-0.5 truncate">
                {{ opt.sublabel }}
              </div>
            </div>
            <Check v-if="opt.value === modelValue" class="w-3.5 h-3.5 text-ink-900 flex-shrink-0" />
          </button>
        </div>
      </transition>
    </Teleport>
  </div>
</template>

<script setup>
/**
 * 【通用暖石风表单下拉选择器（StyleSelect）】
 * 用于数据源编辑弹窗中的数据库类型等表单选择项，同样通过 `<Teleport to="body">` + `fixed` 定位防止被弹窗容器裁剪。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { Check, ChevronDown } from 'lucide-vue-next'

const props = defineProps({
  modelValue: {
    type: [String, Number],
    default: ''
  },
  options: {
    type: Array,
    default: () => []
  },
  disabled: {
    type: Boolean,
    default: false
  },
  placeholder: {
    type: String,
    default: '请选择'
  }
})

const emit = defineEmits(['update:modelValue', 'change'])

const isOpen = ref(false)
const containerRef = ref(null)
const triggerRef = ref(null)
const panelRef = ref(null)
const panelStyle = ref({})

const selectedOption = computed(() =>
  props.options.find((o) => o.value === props.modelValue) || props.options[0] || null
)

const updatePosition = () => {
  if (!triggerRef.value) return
  const rect = triggerRef.value.getBoundingClientRect()
  panelStyle.value = {
    top: `${rect.bottom + 6}px`,
    left: `${rect.left}px`,
    width: `${rect.width}px`
  }
}

const toggleOpen = async () => {
  if (props.disabled) return
  isOpen.value = !isOpen.value
  if (isOpen.value) {
    updatePosition()
    await nextTick()
    updatePosition()
  }
}

const selectOption = (opt) => {
  isOpen.value = false
  if (opt.value !== props.modelValue) {
    emit('update:modelValue', opt.value)
    emit('change', opt.value)
  }
}

const handleClickOutside = (event) => {
  if (!isOpen.value) return
  const inTrigger = containerRef.value && containerRef.value.contains(event.target)
  const inPanel = panelRef.value && panelRef.value.contains(event.target)
  if (!inTrigger && !inPanel) {
    isOpen.value = false
  }
}

const handleKeydown = (event) => {
  if (event.key === 'Escape' && isOpen.value) {
    isOpen.value = false
  }
}

const handleReposition = () => {
  if (isOpen.value) {
    updatePosition()
  }
}

onMounted(() => {
  document.addEventListener('click', handleClickOutside)
  document.addEventListener('keydown', handleKeydown)
  window.addEventListener('resize', handleReposition)
  window.addEventListener('scroll', handleReposition, true)
})

onBeforeUnmount(() => {
  document.removeEventListener('click', handleClickOutside)
  document.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('resize', handleReposition)
  window.removeEventListener('scroll', handleReposition, true)
})
</script>
