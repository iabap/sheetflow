// Normal launches reuse only the local workspace. --test always has its own disposable database.
import {home,newHome,usingLegacyHome,dbName,passwordFile,reserve,credentials} from './local-state.mjs'
const testing=process.argv.includes('--test')
import {spawn,execFileSync} from 'node:child_process'
import {once} from 'node:events'
import {randomBytes} from 'node:crypto'
import net from 'node:net'
import path from 'node:path'
import {tmpdir} from 'node:os'
import {fileURLToPath} from 'node:url'
import {access,mkdtemp,open,readFile,writeFile,unlink,rm} from 'node:fs/promises'
import {createInterface} from 'node:readline/promises'
const v1=fileURLToPath(new URL('../',import.meta.url)),target=path.join(v1,'backend','target'),jar=path.join(target,'sheetflow.jar')
const mysqld=process.env.SHEETFLOW_ISOLATED_MYSQLD||process.env.XZF_ISOLATED_MYSQLD,java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java'
if(!mysqld||!path.isAbsolute(mysqld))throw Error('请将 SHEETFLOW_ISOLATED_MYSQLD（兼容 XZF_ISOLATED_MYSQLD）指向本机 MySQL 8 的 mysqld 可执行文件。')
await access(jar);await access(mysqld)
const dir=testing?await mkdtemp(path.join(tmpdir(),'sheetflow-isolated-ui-')):home,dbSchema=testing?'sheetflow_ui':dbName,data=path.join(dir,'mysql'),init=path.join(dir,'bootstrap.sql'),sleep=ms=>new Promise(r=>setTimeout(r,ms)),secret=()=>randomBytes(24).toString('hex')
const releaseWeb=testing?null:await reserve(18766)
const releaseDb=testing?null:await reserve(13306)
const {root,appPwd,trial,initialized}=testing?{root:secret(),appPwd:secret(),trial:secret(),initialized:false}:await credentials()
const base=path.dirname(path.dirname(mysqld)),mysql=path.join(path.dirname(mysqld),process.platform==='win32'?'mysql.exe':'mysql')
async function port(){let s=net.createServer();s.listen(0,'127.0.0.1');await once(s,'listening');let p=s.address().port;await new Promise(r=>s.close(r));if([13306,18766].includes(p))return port();return p}
const dbPort=testing?await port():13306;let httpPort=testing?await port():18766;while(httpPort===dbPort)httpPort=await port();const url=`http://127.0.0.1:${httpPort}`
const socket=process.platform==='win32'?[]:['--socket='+path.join(dir,'mysql.sock')]
const myArgs=['--no-defaults','--basedir='+base,'--datadir='+data,...socket],clientArgs=['--no-defaults','--protocol=TCP','-h127.0.0.1','-P'+dbPort,'-uroot','--connect-timeout=2','-N','-B'];let db,app,modelServer,owned=false;const children=new Set();
async function start(exe,args,env,log){const h=await open(path.join(dir,log),'a');try{const c=spawn(exe,args,{env,cwd:dir,windowsHide:true,stdio:['ignore',h.fd,h.fd]});await once(c,'spawn');children.add(c);c.once('exit',()=>children.delete(c));return c}finally{await h.close()}}
const waitExit=async(c,ms)=>{if(c.exitCode!=null||c.signalCode)return;let timer;try{await Promise.race([once(c,'exit'),new Promise(r=>{timer=setTimeout(r,ms);timer.unref()})])}finally{clearTimeout(timer)}}
async function stop(c){if(c&&c.exitCode==null&&!c.signalCode){c.kill();await waitExit(c,5000);if(c.exitCode==null&&!c.signalCode){c.kill('SIGKILL');await waitExit(c,3000)}}}
function sql(q){return execFileSync(mysql,[...clientArgs,'-e',q],{env:{...process.env,MYSQL_PWD:root},stdio:['ignore','pipe','pipe'],encoding:'utf8',timeout:4000,windowsHide:true}).trim()}
let cleaning;function cleanup(){return cleaning??=(async()=>{await stop(app);await stop(modelServer);if(owned&&db?.exitCode==null)try{sql('SHUTDOWN')}catch{}if(db)await waitExit(db,4000);for(const c of [...children])await stop(c);await unlink(init).catch(()=>{});if(testing&&!children.size)await rm(dir,{force:true,recursive:true,maxRetries:4,retryDelay:300})})()}
process.once('SIGINT',()=>cleanup().finally(()=>process.exit(130)));process.once('SIGTERM',()=>cleanup().finally(()=>process.exit(143)))
try{
 if(!initialized){
 const setup=await start(mysqld,[...myArgs,'--initialize-insecure'],process.env,'init.log');await waitExit(setup,90000);if(setup.exitCode!==0)throw Error('本地数据库初始化失败')
 await writeFile(init,`ALTER USER 'root'@'localhost' IDENTIFIED BY '${root}';\nCREATE DATABASE ${dbSchema} CHARACTER SET utf8mb4;\nCREATE USER 'ui_app'@'localhost' IDENTIFIED BY '${appPwd}';\nGRANT ALL ON ${dbSchema}.* TO 'ui_app'@'localhost';\n`,{mode:0o600})
 }
 const bootstrap=initialized?[]:['--init-file='+init]
 if(releaseDb)await releaseDb()
 db=await start(mysqld,[...myArgs,'--port='+dbPort,'--bind-address=127.0.0.1','--mysqlx=OFF','--skip-log-bin','--innodb-buffer-pool-size=64M',...bootstrap],process.env,'mysql.log')
 const uuid=/^server-uuid=([a-f0-9-]+)\s*$/im.exec(await readFile(path.join(data,'auto.cnf'),'utf8'))?.[1];if(!uuid)throw Error('本地数据目录未生成实例标识');
 let reason='UUID mismatch';for(let i=0;i<80&&db.exitCode==null;i++){try{if(sql('SELECT @@server_uuid')===uuid){owned=true;break}}catch(e){reason=/ERROR \d+/.exec(String(e.stderr))?.[0]||String(e.code||e.status)}await sleep(250)}if(!owned){const logs=await readFile(path.join(dir,'mysql.log'),'utf8');throw Error(`本地数据库未就绪：${reason}, exit=${db.exitCode}, diagnostics=${(logs.match(/MY-\d+/g)||[]).slice(-5).join(',')}`);}if(!initialized)await unlink(init)
 const cleanEnv=Object.fromEntries(Object.entries(process.env).filter(([k])=>! /^(SPRING_|SERVER_|APP_|DB_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|LOGGING_|MANAGEMENT_)/i.test(k)))
 const env={...cleanEnv,SPRING_PROFILES_ACTIVE:'local-trial',SERVER_ADDRESS:'127.0.0.1',SERVER_PORT:String(httpPort),SERVER_SERVLET_SESSION_COOKIE_NAME:'SHEETFLOW'+httpPort,SPRING_DATASOURCE_URL:`jdbc:mysql://127.0.0.1:${dbPort}/${dbSchema}?sslMode=REQUIRED`,SPRING_DATASOURCE_USERNAME:'ui_app',SPRING_DATASOURCE_PASSWORD:appPwd,APP_DATA_ROOT:path.join(dir,'artifacts'),APP_LOG_DIR:path.join(dir,'logs'),APP_TRIAL_PASSWORD:trial}
 if(testing)env.APP_MODEL_ALLOW_PRIVATE_NETWORK=process.argv.includes('--phase3')?'false':'true'
 else for(const name of ['APP_SECRET_KEY','APP_MODEL_ALLOW_PRIVATE_NETWORK','APP_RETENTION_DAYS']){
   if(process.env[name])env[name]=process.env[name]
 }
 // Reuse a running local Ollama. Only stop the process we launched ourselves.
 if(!testing && (process.env.SHEETFLOW_START_OLLAMA??process.env.XZF_START_OLLAMA)!=='0'){
   const present=await fetch('http://127.0.0.1:11434/api/tags',{signal:AbortSignal.timeout(1200)}).then(r=>r.ok).catch(()=>false)
   if(!present){
     try{
       modelServer=await start('ollama',['serve'],{...process.env,OLLAMA_HOST:'127.0.0.1:11434',OLLAMA_NO_CLOUD:'1'},'ollama.log')
     }catch{console.warn('未能启动本地模型。仍可手动配置模板、试算和导出。')}
   }
 }
 if(releaseWeb)await releaseWeb()
 app=await start(java,['-jar',jar],env,'app.log');let ready=false;for(let i=0;i<150&&app.exitCode==null;i++){try{let r=await fetch(url+'/actuator/health',{signal:AbortSignal.timeout(1500)});if(r.ok&&(await r.json()).status==='UP'){ready=true;break}}catch{}await sleep(400)}if(!ready)throw Error('工作台未就绪，请核对 JDK、数据库版本和端口')
 if(testing&&process.argv.includes('--diagnose')){
   const {verifyDiagnosis}=await import('../frontend/e2e/diagnose.mjs')
   await verifyDiagnosis({url,trial,target})
 }
 else if(testing&&process.argv.includes('--phase3')){
   const {verifyPhase3}=await import('../frontend/e2e/phase3.mjs')
   await verifyPhase3({url,trial,target,ageRun:()=>sql(`UPDATE ${dbSchema}.flow_run SET created_at=NOW() - INTERVAL 120 DAY ORDER BY created_at LIMIT 1`)})
 }
 else if(testing&&process.argv.includes('--phase2')){
   process.env.SHEETFLOW_TEST_URL=url
   process.env.SHEETFLOW_TRIAL_PASSWORD=trial
   process.env.XZF_TEST_URL=url
   process.env.XZF_TRIAL_PASSWORD=trial
   process.chdir(path.join(v1,'frontend'))
   await import('../frontend/e2e/phase2.mjs')
 }
 else if(testing){const {verify}=await import('../frontend/e2e/workbench.mjs');await verify({url,trial,target,dir})}
 else {if(usingLegacyHome)console.log(`提示：当前自动沿用旧数据目录 ${home}；停止服务后可将其迁移至 ${newHome}。`);console.log(`SheetFlow 本地工作台：${url}/login\n账号：trial\n密码文件：${passwordFile}\n按回车停止服务。已发布的模板和批次会保留。`);const rl=createInterface({input:process.stdin,output:process.stdout});try{await rl.question('')}finally{rl.close()}}
}finally{await cleanup()}
