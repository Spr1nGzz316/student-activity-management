<script setup>
import { onMounted, onBeforeUnmount, ref } from 'vue'
import Icon from './Icon.vue'
const props = defineProps({ title: String, busy: Boolean, wide: Boolean })
const emit = defineEmits(['close'])
const box = ref(null)
function dismiss() { if (!props.busy) emit('close') }
onMounted(() => {
  box.value.showModal()
  document.body.classList.add('dialog-open')
})
onBeforeUnmount(() => {
  box.value.close()
  document.body.classList.remove('dialog-open')
})
</script>

<template>
  <dialog ref="box" class="sheet" :class="{wide}" aria-labelledby="sheet-heading" @cancel.prevent="dismiss">
    <div class="sheet-head">
      <h2 id="sheet-heading">{{ title }}</h2>
      <button type="button" class="square" aria-label="关闭" :disabled="busy" @click="dismiss">
        <Icon name="close" :size="22"/>
      </button>
    </div>
    <slot/>
  </dialog>
</template>
