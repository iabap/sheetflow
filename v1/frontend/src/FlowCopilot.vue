<script setup>
import {markRaw} from 'vue'
import {HttpAgent} from '@ag-ui/client'
import FlowChat from './FlowChat.vue'
const props=defineProps({context:Object,book:Object,requestId:Number,code:String,plan:Object,fields:Object,locked:Boolean,preparing:Boolean})
defineEmits(['apply','close','unauthorized'])
const agent=markRaw(new HttpAgent({agentId:'designer',url:'/api/flows/agent?'+new URLSearchParams({code:props.code})}))
</script>
<template>
  <FlowChat :agent="agent" :preparing="preparing" :context="context" :book="book" :request-id="requestId" :plan="plan" :fields="fields" :locked="locked" @apply="$emit('apply',$event)" @close="$emit('close')" @unauthorized="$emit('unauthorized',$event)"/>
</template>
