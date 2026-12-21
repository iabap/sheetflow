// Rowspans omit cells in later rows, so array positions aren't column indices.
function columnIndex(address){
  let n=0
  for(const letter of address){
    if(letter<'A'||letter>'Z')break
    n=n*26+letter.charCodeAt(0)-64
  }
  return n-1
}

// Map each unwrapped label to the extra pixels it may occupy, without resizing
// the columns. A formula displaying "" is occupied, even if its text is empty.
export function textExtensions(lines,widths,occupied){
  const result=new Map()
  for(const {cells} of lines){
    let space=0, next=widths.length
    for(let i=cells.length-1;i>=0;i--){
      const c=cells[i], col=columnIndex(c.address)
      if(col+1!==next || c.borders.includes('r'))space=0
      next=col
      if(c.across!==1 || c.down!==1){
        space=0
        continue
      }
      if(c.blank && !c.note && !occupied(c)){
        space=c.borders.includes('l')?0:space+widths[col]
        continue
      }
      if(c.wrapText===false && c.align==='left')result.set(c.address,space)
      space=0
    }
  }
  return result
}
