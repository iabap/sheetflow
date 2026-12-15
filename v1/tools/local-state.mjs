import {randomBytes} from 'node:crypto'
import {existsSync} from 'node:fs'
import {access,mkdir,readFile,writeFile} from 'node:fs/promises'
import {homedir} from 'node:os'
import path from 'node:path'
import net from 'node:net'
import {once} from 'node:events'

export const newHome=path.join(homedir(),'.sheetflow','v1')
export const legacyHome=path.join(homedir(),'.confirmation-workbench','v1')
export const usingLegacyHome=!existsSync(newHome)&&existsSync(legacyHome)
export const home=usingLegacyHome?legacyHome:newHome
export const dbName=(!existsSync(path.join(home,'mysql','sheetflow_ui'))&&existsSync(path.join(home,'mysql','xzf_ui')))?'xzf_ui':'sheetflow_ui'
export const passwordFile=path.join(home,'trial-password.txt')

export async function reserve(port) {
  const server=net.createServer(socket=>socket.destroy())
  server.listen(port,'127.0.0.1')
  try {await once(server,'listening')}
  catch(e) {
    if(e.code!=='EADDRINUSE') throw e
    throw Error(port===18766?'工作台端口已在使用，请先打开 http://127.0.0.1:18766/login 查看。':'本地数据库端口 13306 已被占用。未连接或修改已有数据库。')
  }
  return ()=>new Promise(resolve=>server.close(resolve))
}

async function exists(file){
  try {await access(file);return true}
  catch(e){if(e.code==='ENOENT')return false;throw e}
}
export async function credentials(){
  await mkdir(home,{recursive:true,mode:0o700})
  const dbFile=path.join(home,'mysql-credentials.json')
  const initialized=await exists(path.join(home,'mysql','auto.cnf'))
  const options={mode:0o600,flag:'wx'}
  if(!await exists(dbFile)){
    if(initialized)throw Error('本地数据库的凭据缺失，已停止启动以保留原数据。')
    const secret=()=>randomBytes(24).toString('hex')
    await writeFile(dbFile,JSON.stringify({root:secret(),appPwd:secret()}),options)
  }
  const {root,appPwd}=JSON.parse(await readFile(dbFile,'utf8'))
  if(![root,appPwd].every(s=>/^[0-9a-f]{48}$/.test(s)))throw Error('本地数据库凭据无效。')
  if(!await exists(passwordFile))await writeFile(passwordFile,randomBytes(16).toString('base64url')+'\n',options)
  const trial=(await readFile(passwordFile,'utf8')).trim()
  if(!/^[!-~]{16,64}$/.test(trial))throw Error('本地登录密码须为 16 至 64 位非空格 ASCII 字符。')
  return {root,appPwd,trial,initialized}
}
