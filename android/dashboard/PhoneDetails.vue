<template>
  <div class="modal-card phone-details">
    <header class="modal-card-head has-tile">
      <span class="_tile is-plain" aria-hidden="true"><img :src="getIconFile(item)" alt=""></span>
      <div class="_text">
        <h3 class="title is-header mb-1">{{ $t('Details') }}</h3>
        <p class="_name-of-file">{{ item.name }}</p>
      </div>
      <button class="close-button" type="button" :aria-label="$t('Close')" @click="$emit('close')">
        <b-icon icon="close-outline" pack="casa" />
      </button>
    </header>
    <section class="modal-card-body">
      <div class="is-flex is-align-items-baseline is-justify-content-space-between is-flex-wrap-wrap">
        <span>{{ $t('Size') }}</span>
        <div class="has-text-right" role="status">
          <span v-if="busy">{{ $t('Calculating…') }}</span>
          <span v-else-if="bytes === null">{{ $t('Unavailable') }}</span>
          <template v-else>
            <strong>{{ formatted }}</strong>
            <p v-if="bytes >= 1024" class="is-size-7">{{ exact }} Bytes</p>
          </template>
        </div>
      </div>
      <p v-if="item.is_dir" class="is-size-7 mt-2">
        {{ $t('Includes all subfolders') }}
      </p>
      <b-button v-if="item.is_dir && !busy && bytes === null" class="mt-3" rounded size="is-small" @click="load">
        {{ $t('Retry') }}
      </b-button>
    </section>
  </div>
</template>

<script>
import { mixin } from '@/mixins/mixin'
import { renderSize } from '@/mixins/file_utils'

// Missing metadata, a refusal and a failed scan must never look like an empty folder.
function sizeInBytes(value) {
  if (typeof value === 'string' && /^\d+$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= 0 ? value : null
}

export default {
  mixins: [mixin],
  props: { item: Object, measure: Function },
  emits: ['close'],
  data() {
    return {
      bytes: this.item.is_dir ? null : sizeInBytes(this.item.size),
      busy: false,
      controller: new AbortController(),
    }
  },
  computed: {
    german() { return this.$i18n.locale.startsWith('de') },
    formatted() {
      const label = renderSize(this.bytes)
      return this.german ? label.replace('.', ',') : label
    },
    exact() { return this.bytes.toLocaleString(this.german ? 'de-DE' : 'en-US') },
  },
  mounted() { if (this.item.is_dir) this.load() },
  beforeUnmount() { this.controller.abort() },
  methods: {
    async load() {
      if (this.busy) return
      this.busy = true
      try {
        this.bytes = sizeInBytes(await this.measure(this.item.path, this.controller.signal))
      } catch {
        this.bytes = null
      } finally {
        this.busy = false
      }
    },
  },
}
</script>

<style scoped>
.phone-details .modal-card-head.has-tile { flex-wrap: nowrap; }
.phone-details ._name-of-file { max-height: 25vh; overflow: auto; overflow-wrap: anywhere; }
</style>
