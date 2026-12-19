<template>
  <div class="relative" ref="containerRef">
    <button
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

    <transition
      enter-active-class="transition duration-150 ease-out"
      enter-from-class="opacity-0 -translate-y-1 scale-[0.98]"
      leave-active-class="transition duration-100 ease-in"
      leave-to-class="opacity-0 -translate-y-1 scale-[0.98]"
    >
      <div
        v-if="isOpen && !disabled"
        class="absolute left-0 right-0 mt-1.5 rounded-xl bg-white border border-slate-200/95 shadow-lift p-1 z-50"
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
  </div>
</template>

<script setup>
/**
 * 【通用暖石风表单下拉选择器（StyleSelect）】
 * 用于数据源编辑弹窗中的数据库类型等表单选择项，替代突兀的原生 `<select>` 控件。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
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

const selectedOption = computed(() =>
  props.options.find((o) => o.value === props.modelValue) || props.options[0] || null
)

const toggleOpen = () => {
  if (props.disabled) return
  isOpen.value = !isOpen.value
}

const selectOption = (opt) => {
  isOpen.value = false
  if (opt.value !== props.modelValue) {
    emit('update:modelValue', opt.value)
    emit('change', opt.value)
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
