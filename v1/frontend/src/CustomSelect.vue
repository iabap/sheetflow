<script setup>
// Keep the underlying value typed (notably 0 rows and numeric version IDs).
// Element Plus supplies listbox focus, arrow keys, Escape and outside-click dismissal.
import { ElSelect, ElOption } from 'element-plus'
defineProps({modelValue:[Number,String], options:{type:Array,required:true}, label:{type:String,required:true}, disabled:Boolean})
const emit=defineEmits(['update:modelValue'])
</script>
<template>
  <ElSelect class="custom-select" :aria-label="label" :empty-values="[null,undefined]" :model-value="modelValue" :disabled="disabled" popper-class="workbench-options" @update:model-value="emit('update:modelValue',$event)">
    <ElOption v-for="o in options" :key="o.value" :value="o.value" :label="o.label" />
  </ElSelect>
</template>
