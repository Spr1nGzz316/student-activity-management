<script setup>
import { nextTick, onMounted, ref } from 'vue'

defineProps({
  title: { type: String, required: true },
  rows: Array,
  loading: Boolean,
  error: String,
  note: String,
  decisionNote: { type: String, default: '保留你的改动，并采纳其他字段的最新值。这里只更新编辑表单，不会保存。' },
  locked: Boolean,
  latest: Boolean,
  canApply: { type: Boolean, default: true },
  nextLabel: { type: String, default: '把我的改动应用到最新表单' }
})
defineEmits(['load', 'reapply'])
const notice = ref(null)
onMounted(async () => {
  await nextTick()
  notice.value?.focus()
})
</script>

<template>
  <section ref="notice" class="version-conflict span2" tabindex="-1" aria-label="版本冲突">
    <h3 role="alert">{{ title }}</h3>
    <p class="muted">未写入这次操作。草稿仍在，请先核对最新值。</p>
    <p v-if="note" class="muted">{{ note }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <template v-if="latest">
      <p class="compare-hint">{{ decisionNote }}</p>
      <table v-if="rows?.length" class="comparison" aria-label="草稿与最新值对照">
        <thead><tr><th scope="col">字段</th><th scope="col">当前草稿</th><th scope="col">后台最新值</th></tr></thead>
        <tbody>
          <tr v-for="row in rows" :key="row.label" :class="{different: row.mine || row.theirs}">
            <th scope="row">{{ row.label }}<span v-if="row.mine && row.theirs">双方均修改</span>
              <span v-else-if="row.mine">我修改</span><span v-else-if="row.theirs">后台已变更</span>
            </th>
            <td>{{ row.draft }}</td><td>{{ row.latest }}</td>
          </tr>
        </tbody>
      </table>
    </template>
    <div class="conflict-actions">
      <button type="button" class="btn outline" :disabled="loading || locked" @click="$emit('load')">
        {{ loading ? '读取中…' : latest ? '重新读取最新值' : '查看最新值' }}
      </button>
      <button v-if="latest && canApply" type="button" class="btn blue-outline" :disabled="loading || locked" @click="$emit('reapply')">
        {{ nextLabel }}
      </button>
    </div>
  </section>
</template>

<style scoped>
.version-conflict {
  padding:14px 16px; border:1px solid #efcb9b; background:#fffaef; border-radius:9px;
}
.version-conflict:focus { outline:none; box-shadow:0 0 0 3px #efcb9b54 }
.version-conflict h3[role=alert] { color:#854714; font-size:16px; margin:0 }
.version-conflict p { margin:4px 0 0; overflow-wrap:anywhere }
.compare-hint { font-size:13px; color:#794a1d }
.comparison { width:100%; table-layout:fixed; border-collapse:collapse; text-align:left; margin:12px 0 0; font-size:13px }
.comparison th,.comparison td { border-bottom:1px solid #ecddc8; padding:8px 9px; overflow-wrap:anywhere; white-space:pre-wrap; vertical-align:top }
.comparison thead { background:#f8e9d3 }
.comparison th:first-child { width:27% }
.comparison tr.different td { background:#fff3dc }
.comparison tbody th span { display:block; color:#8a4b1b; font-size:12px; font-weight:400 }
.conflict-actions { display:flex; flex-wrap:wrap; gap:7px; margin-top:12px }
.conflict-actions .btn { min-height:38px; padding:0 12px; font-size:13px }
@media(max-width:520px) {
  .version-conflict { padding:10px }
  .comparison th,.comparison td { padding:5px }
  .conflict-actions .btn { white-space:normal; height:auto; text-align:left }
}
</style>
