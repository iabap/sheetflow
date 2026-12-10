export const JXLS = 'JXLS_3'
export function templateRequest(profileId, file, mode, rows) {
  const body = new FormData()
  body.append('profileId', String(profileId)); body.append('template', file); body.append('templateMode', mode)
  if (rows !== undefined) body.append('rows', String(rows))
  return body
}
// No replacement: omit mode as well as file, so the server inherits the locked parent version.
export function appendReplacement(body, review) {
  if (review.busy) throw new Error('母版仍在处理中。')
  if (!review.file) return
  if (!review.valid || ![JXLS, 'ANCHOR_V1'].includes(review.mode)) throw new Error('请先完成当前母版校验。')
  body.append('template', review.file); body.append('templateMode', review.mode)
}
