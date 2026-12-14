// Only the current format is offered by the editor. Keep the wire value out of the UI.
export const JXLS = 'JXLS_3'

export function templateRequest(profileId, file, rows) {
  const body = new FormData()
  body.set('profileId', String(profileId))
  body.set('templateMode', JXLS)
  if (file) body.set('template', file)
  if (rows !== undefined) body.set('rows', String(rows))
  return body
}

export async function appendReplacement(body, review, hasTemplate, standardFile) {
  if (review.pending) throw new Error('请先应用标注。')
  if (review.busy) throw new Error('模板仍在处理中。')
  if (review.file && !review.valid) throw new Error('请先完成模板校验。')
  if (!review.file && hasTemplate) return
  // A profile without a current-format file must publish the standard shown in the preview.
  body.set('template', review.file || await standardFile())
  body.set('templateMode', JXLS)
}
