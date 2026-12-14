<script setup>
import {markRaw} from 'vue'
import {CopilotKitProvider} from '@copilotkit/vue/v2'
import {HttpAgent} from '@ag-ui/client'
import FlowChat from './FlowChat.vue'
const props=defineProps({context:Object,book:Object,requestId:Number,code:String,plan:Object,fields:Object,locked:Boolean})
defineEmits(['apply','close','unauthorized'])
const agents=markRaw({designer:new HttpAgent({agentId:'designer',url:'/api/flows/agent?'+new URLSearchParams({code:props.code})})})
</script>
<template>
  <CopilotKitProvider :self-managed-agents="agents" :enable-inspector="false" :default-web-m-c-p-tools="false">
    <FlowChat :context="context" :book="book" :request-id="requestId" :plan="plan" :fields="fields" :locked="locked" @apply="$emit('apply',$event)" @close="$emit('close')" @unauthorized="$emit('unauthorized',$event)"/>
  </CopilotKitProvider>
</template>
