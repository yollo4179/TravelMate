<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { VisitConditionLabels, areaLabel, placeDistance, placeTexts } from '@/conversation/contracts'

const props = defineProps({
  place: { type: Object, required: true },
  // 서버가 적용한 위치. 위치 없이 찾았으면 없다.
  location: { type: Object, default: null },
  // 이 화면에만 있는 현재 좌표.
  here: { type: Object, default: null },
  lines: { type: Array, default: () => [] },
  selected: { type: Boolean, default: false },
})
defineEmits(['pick'])

const distance = computed(() => placeDistance(props.place, props.location, props.here))
const texts = computed(() => placeTexts(props.place.description, props.lines))
const visitCondition = computed(() => props.place.visitCondition)

const introduction = ref(null)
const expanded = ref(false)
const cut = ref(false)
async function measure() {
  await nextTick()
  if (!introduction.value || expanded.value) return
  cut.value = introduction.value.scrollHeight > introduction.value.clientHeight + 1
}
onMounted(measure)
watch(() => texts.value.introduction, measure)
</script>
<template>
  <article class="place-card">
    <img v-if="place.imageUrl" :src="place.imageUrl" :alt="place.name" />
    <b>{{ place.name }}</b>
    <span>{{ areaLabel(place) }}</span>
    <span v-if="distance" class="distance">{{ distance }}</span>
    <p v-if="place.walkableFact" class="walkable-fact">{{ place.walkableFact }}</p>
    <p v-if="place.closingNotice" class="closing-notice">{{ place.closingNotice }}</p>
    <p v-if="visitCondition" class="visit-condition">
      <strong>{{ VisitConditionLabels[visitCondition.type] }}</strong>
      <a
        v-if="visitCondition.sourceUrl"
        :href="visitCondition.sourceUrl"
        :title="visitCondition.quote"
        target="_blank"
        rel="noopener noreferrer"
        >출처: {{ visitCondition.source }}</a
      ><small v-else :title="visitCondition.quote">출처: {{ visitCondition.source }}</small>
    </p>
    <button type="button" class="pick" :aria-pressed="selected" @click="$emit('pick', place)">
      {{ selected ? '기준으로 고름' : '여기를 기준으로' }}
    </button>
    <ul v-if="texts.lines.length" class="place-notes">
      <li v-for="line in texts.lines" :key="line.kind + line.text" :class="line.kind.toLowerCase()">
        {{ line.text }}
        <details v-if="line.citations.length">
          <summary>원문 {{ line.citations.length }}개</summary>
          <blockquote
            v-for="citation in line.citations"
            :key="citation.evidenceId + citation.quote"
          >
            {{ citation.quote }}
          </blockquote>
        </details>
      </li>
    </ul>
    <template v-if="texts.introduction">
      <p ref="introduction" class="introduction" :class="{ expanded }">{{ texts.introduction }}</p>
      <button
        v-if="cut"
        type="button"
        class="more"
        :aria-expanded="expanded"
        @click="expanded = !expanded"
      >
        {{ expanded ? '접기' : '더 보기' }}
      </button>
    </template>
  </article>
</template>
<style scoped>
.place-card {
  flex: 1 1 160px;
  max-width: 280px;
  border: 1px solid #e4edf1;
  border-radius: 16px;
  padding: 10px;
  background: white;
  font-size: 12px;
}
img {
  width: 100%;
  height: 110px;
  object-fit: cover;
  border-radius: 10px;
  margin-bottom: 8px;
}
b,
span {
  display: block;
}
b {
  font-size: 14px;
}
span {
  font-size: 11px;
  color: #6d8494;
}
.distance {
  color: #2772b5;
  font-size: 12px;
  margin-top: 3px;
}
p {
  margin: 7px 0 0;
}
.walkable-fact {
  color: #1f6b4a;
}
.closing-notice {
  color: #a4541c;
  font-weight: 600;
}
.visit-condition strong {
  display: inline-block;
  margin-right: 6px;
  padding: 2px 8px;
  border-radius: 9px;
  background: #fff0d6;
  color: #8a5a00;
  font-size: 11px;
}
.visit-condition a,
.visit-condition small {
  font-size: 10px;
  color: #6d8494;
}
.pick,
.more {
  border-radius: 10px;
  background: white;
  color: #2772b5;
  font-size: 11px;
}
.pick {
  margin-top: 7px;
  border: 1px solid #cfe0ee;
  padding: 4px 9px;
}
.pick[aria-pressed='true'] {
  background: #2772b5;
  color: white;
}
.introduction {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  line-clamp: 3;
  overflow: hidden;
  line-height: 1.6;
}
.introduction.expanded {
  display: block;
}
.more {
  border: 0;
  padding: 3px 0;
}
.place-notes {
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}
.place-notes li {
  margin-top: 5px;
}
.confirmed {
  color: #1f6b4a;
}
.caution {
  color: #a4541c;
}
.uncertain,
.unverified {
  color: #6b7f8c;
}
details {
  margin-top: 6px;
}
summary {
  cursor: pointer;
}
blockquote {
  margin: 4px 0 0;
  padding-left: 8px;
  border-left: 2px solid #d5e2ea;
  font-size: 12px;
}
@media (max-width: 800px) {
  /* 좁은 화면에서는 옆으로 넘겨 본다. */
  .place-card {
    flex: 0 0 240px;
  }
}
</style>
