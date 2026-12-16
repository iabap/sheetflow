export const defaultAssistantWidth=348

// The assistant shares the whole workspace with the outline and canvas.
// Even on a small desktop the user must be able to divide it equally.
export function assistantSize(total,{width,split}){
  const min=320,half=total/2
  const max=Math.max(min,half,Math.min(Math.floor(total*.6),total-540))
  const preferred=Number.isFinite(width)?width:defaultAssistantWidth
  return {min,max,width:Math.max(min,Math.min(max,split?half:preferred))}
}
