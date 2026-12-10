// Format server decimals as text, never sum accounting amounts using JS Number.
export function money(value){if(value==null)return '—';const s=String(value), m=/^(-?)(\d+)(?:\.(\d{1,2}))?$/.exec(s);return m?m[1]+m[2].replace(/\B(?=(\d{3})+(?!\d))/g,',')+'.'+(m[3]||'').padEnd(2,'0'):'—'}
export function issuesFor(letter,issues){const ar=new Set(letter.arLines.map(l=>l.row)),ledger=new Set(letter.ledgerLines.map(l=>l.row));return issues.filter(i=>i.groups?.includes(letter.group)||(i.source==='ar'?ar:ledger).has(i.row))}
export function classification(letter,issues){return letter.blocked?'阻断':issues.length?'告警':'通过'}
