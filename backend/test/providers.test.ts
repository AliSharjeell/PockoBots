import { test } from "node:test";
import assert from "node:assert/strict";
import { access,mkdir,mkdtemp,readFile,rm,writeFile,chmod } from "node:fs/promises";
import { MobileTasks } from "../src/mobile-tasks.js";
import http from "node:http";
import { Workspace } from "../src/workspace.js";
import { Sessions } from "../src/sessions.js";
import { Processes } from "../src/processes.js";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import express from "express";
import { Type } from "typebox";
import { FREE_TIER_PROVIDERS, SubscriptionProviders, executeProvider, geminiApiKey, geminiAuthenticated, geminiModelArgs, installCommand, looksLikeOpenRouterKey, openCodeSignedIn, openRouterKey, parseCliVersion, providerCatalog, providerText, registerProviderRoutes, saveOpenRouterKey, signedInFromOutput } from "../src/providers.js";
import { Store, defaults, validateSettings } from "../src/storage.js";
import { FALLBACK_MODELS } from "../src/provider-models.js";

test("subscription provider uses a real process and MCP bridge without importing credentials",async()=>{
 const root=await mkdtemp(join(tmpdir(),"pocko-provider-test-"));const runtime=new SubscriptionProviders(()=>({command:process.execPath,args:[fileURLToPath(new URL('./fixtures/provider-cli.mjs',import.meta.url))]}));
 const app=express();app.use(express.json());let receipt="",run="",secret="";
 app.post('/api/provider-tools/:run/:operation',async(req,res)=>{try{assert.equal(req.headers.authorization,'Bearer owner-token');run=req.params.run;secret=String(req.headers['x-provider-bridge-token']);res.json(await runtime.bridge(run,secret,req.params.operation,req.body));}catch(error:any){res.status(400).json({error:error.message});}});
 const server=app.listen(0,'127.0.0.1');await new Promise<void>(r=>server.on('listening',r));runtime.configure('http://127.0.0.1:'+(server.address() as any).port,'owner-token');
 try{const output=await runtime.run('codex',{cwd:root,prompt:'Save a note',tools:[{name:'write_note',label:'Write note',description:'Test tool',parameters:Type.Object({text:Type.String()}),execute:async(_id,p:any)=>{receipt=p.text;return {content:[{type:'text',text:'Saved'}],details:{}};}}],signal:new AbortController().signal});assert.equal(output,'The subscription CLI used the PockoBots tool');assert.match(receipt,/real provider MCP bridge/);await assert.rejects(runtime.bridge(run,secret,'list',{}),/expired/);assert.equal(providerText({type:'item.completed',item:{type:'reasoning',text:'secret'}}),undefined);}
 finally{await new Promise<void>(r=>server.close(()=>r()));await rm(root,{recursive:true,force:true});}
});

test("subscription process cancellation stops the child and reports cancellation",async()=>{
 const abort=new AbortController();const running=executeProvider(process.execPath,['-e','setInterval(()=>{},1000)'],{cwd:tmpdir(),env:process.env,signal:abort.signal});setTimeout(()=>abort.abort(),100);await assert.rejects(running,/cancelled/);
});

test("provider settings keep BYOK and distinguish unsupported subscriptions",()=>{
 assert.equal(validateSettings({},defaults).executionProvider,'byok');const selected=validateSettings({executionProvider:'codex',providerModel:'default'},defaults);assert.equal(selected.executionProvider,'codex');assert.equal(selected.apiKey,'');assert.throws(()=>validateSettings({executionProvider:'made-up'},defaults),/Invalid execution/);assert.equal(providerCatalog.find(p=>p.id==='freebuff'),undefined);assert.equal(providerCatalog.find(p=>p.id==='antigravity'),undefined);assert.equal(providerCatalog.find(p=>p.id==='commandcode'),undefined);
});


test("Gemini text deltas assemble and provider-reported failures stay failures",async()=>{
 const script='console.log(JSON.stringify({type:"message",role:"assistant",content:"Hello",delta:true}));console.log(JSON.stringify({type:"message",role:"assistant",content:" world",delta:true}));';
 assert.equal(await executeProvider(process.execPath,['-e',script],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal}),"Hello world");
 await assert.rejects(executeProvider(process.execPath,['-e','console.log(JSON.stringify({type:"result",is_error:true,result:"Account unavailable"}))'],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal}),/successful text/);
});


test("subscription sessions run without BYOK, require shell consent and persist the same chat",async()=>{
 const root=await mkdtemp(join(tmpdir(),"pocko-subscription-session-"));const store=new Store(join(root,"state"));await store.init();const workspace=new Workspace(join(root,"project"));await workspace.init();let received="";
 const runtime={run:async(_id:string,options:any)=>{received=options.prompt;assert.ok(options.tools.some((t:any)=>t.name==="write_file"));return "Saved with subscription credentials owned by the vendor CLI";}} as unknown as SubscriptionProviders;
 const settings=validateSettings({executionProvider:"codex"},defaults);const sessions=new Sessions(store,workspace,new Processes(()=>{}),()=>settings,()=>{},undefined,runtime);await sessions.init();const session=await sessions.create();
 try{await assert.rejects(sessions.prompt(session.id,"Remember my project"),/shell access/);sessions.setTrust(session.id,true);await sessions.prompt(session.id,"Remember my project");for(let i=0;sessions.state(session.id).busy&&i<100;i++)await new Promise(r=>setTimeout(r,5));assert.equal(sessions.state(session.id).busy,false);assert.match(received,/Remember my project/);assert.equal(settings.apiKey,"");assert.equal(sessions.state(session.id).messages.length,2);await sessions.persist();const reopened=new Sessions(store,workspace,new Processes(()=>{}),()=>settings,()=>{});await reopened.init();assert.equal(reopened.state(session.id).messages.length,2);assert.equal((reopened.state(session.id).messages.at(-1) as any).stopReason,"stop");}
 finally{sessions.stopAll();await rm(root,{recursive:true,force:true});}
});


test("subscription phone task observes and verifies through the same guarded MCP bridge without BYOK",async()=>{
 const root=await mkdtemp(join(tmpdir(),"pocko-subscription-phone-"));const store=new Store(root);await store.init();let observations=0;
 const native=http.createServer((req,res)=>{assert.equal(req.headers["x-artemis-token"],"phone-token");res.setHeader("Content-Type","application/json");if(req.url?.startsWith("/ping"))res.end(JSON.stringify({success:true,authenticated:true,task_allowed:true}));else{observations++;res.end(JSON.stringify({success:true,width:1000,height:2000,package:"com.android.settings",elements:[{text:"Battery",enabled:true,bounds:"[0,0][100,100]"}],has_screenshot:false}));}});
 await new Promise<void>(r=>native.listen(0,"127.0.0.1",r));const runtime=new SubscriptionProviders(()=>({command:process.execPath,args:[fileURLToPath(new URL("./fixtures/provider-cli.mjs",import.meta.url))]}));
 const app=express();app.use(express.json());app.post("/api/provider-tools/:run/:operation",async(req,res)=>{try{assert.equal(req.headers.authorization,"Bearer owner-token");res.json(await runtime.bridge(req.params.run,String(req.headers["x-provider-bridge-token"]),req.params.operation,req.body));}catch(e:any){res.status(400).json({error:e.message});}});const server=app.listen(0,"127.0.0.1");await new Promise<void>(r=>server.on("listening",r));runtime.configure("http://127.0.0.1:"+(server.address() as any).port,"owner-token");
 const mobile=new MobileTasks(store,()=>validateSettings({executionProvider:"codex"},defaults),"phone-token",()=>{},"http://127.0.0.1:"+(native.address() as any).port,runtime);await mobile.init();
 try{const task=await mobile.create("Verify the Battery screen");await mobile.start(task.id);const deadline=Date.now()+15000;while(mobile.anyBusy()&&Date.now()<deadline)await new Promise(r=>setTimeout(r,25));assert.equal(mobile.anyBusy(),false);assert.equal(mobile.state(task.id).status,"completed");assert.equal(observations,1);assert.match(mobile.state(task.id).output,/subscription phone tools/);assert.equal(mobile.state(task.id).steps,2);}
 finally{mobile.stopAll();await new Promise<void>(r=>server.close(()=>r()));await new Promise<void>(r=>native.close(()=>r()));await rm(root,{recursive:true,force:true});}
});


test("CLI installation deduplicates running installs and scopes progress to its provider",async()=>{
 const jobs=new Map<string,any>();let starts=0;
 const processes={jobs,start:(command:string)=>{starts++;const job={id:"install-"+starts,status:"running",exitCode:null,output:"Downloading packages",command};jobs.set(job.id,job);return job;}} as unknown as Processes;
 const app=express();app.use(express.json());registerProviderRoutes(app,{port:8787,root:tmpdir(),processes,terminals:{} as any,token:"test"});
 const server=app.listen(0,"127.0.0.1");await new Promise<void>(r=>server.on("listening",r));const base="http://127.0.0.1:"+(server.address() as any).port;
 try{
  const first=await (await fetch(base+"/api/providers/codex/install",{method:"POST"})).json() as any;
  const second=await (await fetch(base+"/api/providers/codex/install",{method:"POST"})).json() as any;
  assert.equal(first.id,second.id);assert.equal(starts,1);assert.match(first.command,/--no-fund --no-audit/);
  assert.equal((await fetch(base+"/api/providers/claude/install/"+first.id)).status,404);
  jobs.get(first.id).status="exited";jobs.get(first.id).exitCode=1;jobs.get(first.id).output="npm error: network unavailable";
  const failure=await (await fetch(base+"/api/providers/codex/install/"+first.id)).json() as any;assert.equal(failure.exitCode,1);assert.match(failure.output,/network unavailable/);
  await fetch(base+"/api/providers/codex/install",{method:"POST"});assert.equal(starts,2);
 }finally{await new Promise<void>(r=>server.close(()=>r()));}
});


test("the catalog carries the vendor CLIs that can be installed and signed in",()=>{
 for(const id of ["codex","claude","opencode","gemini","grok","cursor"]){const entry=providerCatalog.find(p=>p.id===id);assert.ok(entry,id+" is missing");assert.equal(entry.supported,true);}
 assert.equal(providerCatalog.find(p=>p.id==="grok")?.command,"grok");
 assert.equal(providerCatalog.find(p=>p.id==="cursor")?.command,"cursor-agent");
 assert.equal(validateSettings({executionProvider:"grok"},defaults).executionProvider,"grok");
 assert.equal(validateSettings({executionProvider:"cursor"},defaults).executionProvider,"cursor");
});

test("parseCliVersion ignores PRoot/CLI stderr warnings and extracts the real version",()=>{
 assert.equal(parseCliVersion("codex-cli 0.180.0\n","WARNING: failed to clean up stale arg0 temp dirs: Function not implemented (os error 38)\n"),"codex-cli 0.180.0");
 assert.equal(parseCliVersion("","WARNING: failed to clean up stale arg0 temp dirs: Function not implemented (os error 38)\n"),"");
 assert.equal(parseCliVersion("","1.19.5\n"),"1.19.5");
});

test("npm flags are only given to npm",()=>{
 assert.match(installCommand({install:"npm install -g @openai/codex"}),/--no-fund --no-audit/);
 // The CLI lands in the app's own storage, so it survives the runtime being unpacked again.
 assert.match(installCommand({install:"npm install -g @openai/codex"}),/--prefix "\$HOME\/.local"/);
 const cursor=providerCatalog.find(p=>p.id==="cursor")!;
 assert.doesNotMatch(installCommand(cursor),/--no-fund/);
 assert.match(installCommand(cursor),/cursor\.com\/install/);
});

test("the providers route carries a model list for every provider",async()=>{
 const jobs=new Map<string,any>();
 const processes={jobs,start:()=>({id:"job",status:"running",exitCode:null,output:""})} as unknown as Processes;
 const app=express();app.use(express.json());registerProviderRoutes(app,{port:8787,root:tmpdir(),processes,terminals:{} as any,token:"test"});
 const server=app.listen(0,"127.0.0.1");await new Promise<void>(r=>server.on("listening",r));
 const base="http://127.0.0.1:"+(server.address() as any).port;
 try{
  const providers=await (await fetch(base+"/api/providers")).json() as any[];
  const codex=providers.find(p=>p.id==="codex");
  assert.ok(Array.isArray(codex.models)&&codex.models.length>0);
  assert.equal(codex.modelSource,"fallback");
  const models=await (await fetch(base+"/api/providers/claude/models")).json() as any;
  assert.ok(Array.isArray(models.models)&&models.models.length>0);
  assert.ok(models.models.some((m:any)=>m.name.includes("Claude")));
 }finally{await new Promise<void>(r=>server.close(()=>r()));}
});


test("a CLI that is on the phone is reported as installed even when it answers slowly",async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-cli-"));
 const script=join(dir,"codex");
 await writeFile(script,"#!/bin/sh\nsleep 30\n");
 await chmod(script,0o755);
 const before=process.env.PATH;
 process.env.PATH=dir+(process.platform==="win32"?";":":")+before;
 try{
  const providers=new SubscriptionProviders();
  // The CLI is found without being started, so the reading does not wait for a slow start-up.
  const status=await providers.status(true);
  const codex=status.find(p=>p.id==="codex");
  assert.equal(codex.installed,true);
  assert.equal(codex.signInKnown,false);
 }finally{process.env.PATH=before;await rm(dir,{recursive:true,force:true});}
});

// The version is asked of the CLI itself, and a Windows host cannot run a shell script as one.
test("an installation that finishes lets the next reading find the CLI and its version",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-cli-"));
 const script=join(dir,"codex");
 await writeFile(script,"#!/bin/sh\necho 1.2.3\n");
 await chmod(script,0o755);
 // Windows runs the batch file; the shell script is what the shell finds.
 await writeFile(join(dir,"codex.cmd"),"@echo off\r\necho 1.2.3\r\n");
 const before=process.env.PATH;
 process.env.PATH=dir+(process.platform==="win32"?";":":")+before;
 try{
  const providers=new SubscriptionProviders();
  await providers.status(true);
  let version="";
  for(let i=0;i<40;i++){await new Promise(r=>setTimeout(r,250));const rows=await providers.status();version=rows.find(p=>p.id==="codex")?.version??"";if(version)break;}
  assert.equal(version,"1.2.3");
 }finally{process.env.PATH=before;await rm(dir,{recursive:true,force:true});}
});


test("an Agent Client Protocol agent's session update is read as what it said",()=>{
 assert.equal(providerText({sessionUpdate:"agent_message_chunk",content:{type:"text",text:"Grok answered"}}),"Grok answered");
 assert.equal(providerText({sessionUpdate:"agent_thought_chunk",content:{type:"text",text:"thinking"}}),undefined);
});

test("a CLI that answers in plain text still answers",async()=>{
 const script='console.log("Cursor answered in plain text");';
 assert.equal(await executeProvider(process.execPath,['-e',script],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal}),"Cursor answered in plain text");
});


test("OpenCode runs its free models without an account",()=>{
 assert.equal(FREE_TIER_PROVIDERS.has("opencode"),true);
 for(const id of ["codex","claude","gemini","grok","cursor"])assert.equal(FREE_TIER_PROVIDERS.has(id),false,id+" needs an account");
 assert.ok(FALLBACK_MODELS.opencode.length>8);
 assert.ok(FALLBACK_MODELS.opencode.every(m=>m.id.startsWith("opencode/")));
});

test("Auto is passed to the Gemini CLI as a model, and a named model is passed as it is",()=>{
 assert.deepEqual(geminiModelArgs("auto"),["--model","auto"]);
 assert.deepEqual(geminiModelArgs("gemini-3.8-flash"),["--model","gemini-3.8-flash"]);
 // The CLI's own default is Auto, so a provider default names nothing.
 assert.deepEqual(geminiModelArgs("default"),[]);
 assert.deepEqual(geminiModelArgs(""),[]);
 assert.deepEqual(geminiModelArgs(undefined),[]);
});

test("an OpenRouter key is kept in the OpenCode account file, and its models follow it",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-openrouter-"));const before={XDG:process.env.XDG_DATA_HOME,KEY:process.env.OPENROUTER_API_KEY};
 process.env.XDG_DATA_HOME=dir;delete process.env.OPENROUTER_API_KEY;
 try{
  assert.equal(await openRouterKey(),"");
  assert.equal(looksLikeOpenRouterKey("sk-or-v1-abcdefghij"),true);
  assert.equal(looksLikeOpenRouterKey("sk-or-v1-"),false);
  assert.equal(looksLikeOpenRouterKey("sk-live-abcdefghij"),false);
  // A key that is not an OpenRouter key is refused with the place to get one.
  await assert.rejects(saveOpenRouterKey("hello"),/openrouter\.ai\/settings\/keys/);
  await saveOpenRouterKey("  sk-or-v1-abcdefghij  ");
  const saved=JSON.parse(await readFile(join(dir,"opencode","auth.json"),"utf8"));
  assert.deepEqual(saved,{openrouter:{type:"api",key:"sk-or-v1-abcdefghij"}});
  assert.equal(await openRouterKey(),"sk-or-v1-abcdefghij");
  // Every other account in the file is kept, and a new key replaces the old one.
  await writeFile(join(dir,"opencode","auth.json"),JSON.stringify({anthropic:{type:"oauth",refresh:"r",access:"a"},openrouter:{type:"api",key:"sk-or-v1-oldoldold"}}));
  await saveOpenRouterKey("sk-or-v1-newnewnew");
  const kept=JSON.parse(await readFile(join(dir,"opencode","auth.json"),"utf8"));
  assert.deepEqual(kept.anthropic,{type:"oauth",refresh:"r",access:"a"});
  assert.equal(kept.openrouter.key,"sk-or-v1-newnewnew");
  // The environment is the CLI's other way in, and it is read first.
  process.env.OPENROUTER_API_KEY="sk-or-v1-fromenv1234";
  assert.equal(await openRouterKey(),"sk-or-v1-fromenv1234");
 }finally{
  if(before.XDG===undefined)delete process.env.XDG_DATA_HOME;else process.env.XDG_DATA_HOME=before.XDG;
  if(before.KEY===undefined)delete process.env.OPENROUTER_API_KEY;else process.env.OPENROUTER_API_KEY=before.KEY;
  await rm(dir,{recursive:true,force:true});
 }
});

test("an OpenRouter account in the OpenCode file counts as a signed-in account",()=>{
 assert.equal(openCodeSignedIn({openrouter:{type:"api",key:"sk-or-v1-abcdefghij"}}),true);
 assert.equal(openCodeSignedIn({anthropic:{type:"oauth",refresh:"r"}}),true);
 assert.equal(openCodeSignedIn({openrouter:{type:"api"}}),false);
 assert.equal(openCodeSignedIn({}),false);
 assert.equal(openCodeSignedIn(null),false);
});

test("a Gemini account saved under another home is still found",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-gemini-home-"));const empty=join(dir,"empty"),other=join(dir,"other");
 await mkdir(empty,{recursive:true});await mkdir(join(other,".gemini"),{recursive:true});
 const before={HOME:process.env.HOME,GEMINI_HOME:process.env.GEMINI_CLI_HOME,KEY:process.env.GEMINI_API_KEY};
 process.env.HOME=empty;process.env.GEMINI_CLI_HOME=other;delete process.env.GEMINI_API_KEY;
 try{
  assert.equal(await geminiAuthenticated(),false);
  // The terminal that signed in had another home than the backend has now.
  await writeFile(join(other,".gemini","oauth_creds.json"),JSON.stringify({refresh_token:"token"}));
  assert.equal(await geminiAuthenticated(),true);
  // An API key stored there counts as well.
  await writeFile(join(other,".gemini",".env"),"GEMINI_API_KEY=other-home-key\n");
  assert.equal(await geminiApiKey(),"other-home-key");
 }finally{
  if(before.HOME===undefined)delete process.env.HOME;else process.env.HOME=before.HOME;
  if(before.GEMINI_HOME===undefined)delete process.env.GEMINI_CLI_HOME;else process.env.GEMINI_CLI_HOME=before.GEMINI_HOME;
  if(before.KEY===undefined)delete process.env.GEMINI_API_KEY;else process.env.GEMINI_API_KEY=before.KEY;
  await rm(dir,{recursive:true,force:true});
 }
});

test("an OpenCode account file is found under the CLI's documented home",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-opencode-home-"));const home=join(dir,"home");
 await mkdir(join(home,".local","share","opencode"),{recursive:true});
 const before={HOME:process.env.HOME,XDG:process.env.XDG_DATA_HOME,KEY:process.env.OPENROUTER_API_KEY};
 process.env.HOME=home;delete process.env.XDG_DATA_HOME;delete process.env.OPENROUTER_API_KEY;
 try{
  await writeFile(join(home,".local","share","opencode","auth.json"),JSON.stringify({openrouter:{type:"api",key:"sk-or-v1-homelook"}}));
  assert.equal(await openRouterKey(),"sk-or-v1-homelook");
 }finally{
  if(before.HOME===undefined)delete process.env.HOME;else process.env.HOME=before.HOME;
  if(before.XDG===undefined)delete process.env.XDG_DATA_HOME;else process.env.XDG_DATA_HOME=before.XDG;
  if(before.KEY===undefined)delete process.env.OPENROUTER_API_KEY;else process.env.OPENROUTER_API_KEY=before.KEY;
  await rm(dir,{recursive:true,force:true});
 }
});

test("Refresh reads a provider's account again, so a CLI sign-in shows as signed in",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-refresh-"));const home=join(dir,"home"),bin=join(dir,"bin");
 await mkdir(home,{recursive:true});await mkdir(bin,{recursive:true});
 // A Gemini CLI that answers nothing: the files are the only account it has.
 await writeFile(join(bin,"gemini"),"#!/bin/sh\nexit 1\n");await chmod(join(bin,"gemini"),0o755);
 const before={PATH:process.env.PATH,HOME:process.env.HOME,GEMINI_HOME:process.env.GEMINI_CLI_HOME,KEY:process.env.GEMINI_API_KEY};
 process.env.PATH=bin+":"+before.PATH;process.env.HOME=home;delete process.env.GEMINI_CLI_HOME;delete process.env.GEMINI_API_KEY;
 try{
  const providers=new SubscriptionProviders();
  const waitFor=async(want:boolean)=>{const deadline=Date.now()+8000;let row:any=null;
   while(Date.now()<deadline){const rows=await providers.status(true);row=rows.find(r=>r.id==="gemini");if(row?.signInKnown&&row.authenticated===want)return row;await new Promise(r=>setTimeout(r,100));}
   return row;};
  assert.equal((await waitFor(false))?.authenticated,false);
  await mkdir(join(home,".gemini"),{recursive:true});
  await writeFile(join(home,".gemini","oauth_creds.json"),JSON.stringify({refresh_token:"token"}));
  // The same refresh the screen's button asks for.
  assert.equal((await waitFor(true))?.authenticated,true);
 }finally{
  process.env.PATH=before.PATH;if(before.HOME===undefined)delete process.env.HOME;else process.env.HOME=before.HOME;
  if(before.GEMINI_HOME===undefined)delete process.env.GEMINI_CLI_HOME;else process.env.GEMINI_CLI_HOME=before.GEMINI_HOME;
  if(before.KEY===undefined)delete process.env.GEMINI_API_KEY;else process.env.GEMINI_API_KEY=before.KEY;
  await rm(dir,{recursive:true,force:true});
 }
});

test("a Gemini API key counts as a signed-in account, like an OAuth token does",async()=>{
 const home=await mkdtemp(join(tmpdir(),"pocko-gemini-"));const before=process.env.HOME;const beforeKey=process.env.GEMINI_API_KEY;
 process.env.HOME=home;delete process.env.GEMINI_API_KEY;
 try{
  assert.equal(await geminiAuthenticated(),false);
  await mkdir(join(home,".gemini"),{recursive:true});
  await writeFile(join(home,".gemini","settings.json"),JSON.stringify({security:{auth:{selectedType:"gemini-api-key"}}}));
  await writeFile(join(home,".gemini",".env"),"GEMINI_API_KEY=stored-key-123\n");
  assert.equal(await geminiApiKey(),"stored-key-123");
  assert.equal(await geminiAuthenticated(),true);
  await rm(join(home,".gemini",".env"));
  process.env.GEMINI_API_KEY="env-key-456";
  assert.equal(await geminiApiKey(),"env-key-456");
  assert.equal(await geminiAuthenticated(),true);
  delete process.env.GEMINI_API_KEY;
  await writeFile(join(home,".gemini","oauth_creds.json"),JSON.stringify({refresh_token:"token"}));
  assert.equal(await geminiAuthenticated(),true);
 }finally{process.env.HOME=before;if(beforeKey===undefined)delete process.env.GEMINI_API_KEY;else process.env.GEMINI_API_KEY=beforeKey;await rm(home,{recursive:true,force:true});}
});

test("a sign-in state that nobody reported stays unknown instead of signed out",async()=>{
 assert.equal(signedInFromOutput(""),null);
 assert.equal(signedInFromOutput("Not logged in. Run grok login."),false);
 assert.equal(signedInFromOutput("Signed in as dev@example.com"),true);
 assert.equal(signedInFromOutput("Account: dev@example.com"),true);
 assert.equal(signedInFromOutput("Fetching status..."),null);
 // A CLI that never answers is unknown, so the screen keeps checking.
 const slow=await new SubscriptionProviders(()=>({command:process.execPath,args:[]})).status(true);
 assert.ok(Array.isArray(slow));
});

test("a provider's own words on stderr reach the error, with secrets redacted",async()=>{
 const secret="sk-live-abcdef1234567890";
 process.env.POCKO_TEST_SECRET_KEY=secret;
 try{
  await assert.rejects(
   executeProvider(process.execPath,["-e",`console.error("auth failed for ${secret}");process.exit(2)`],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal}),
   (error:any)=>{const message=String(error.message);assert.match(message,/Provider CLI stopped \(2\)/);assert.match(message,/auth failed for/);assert.doesNotMatch(message,/sk-live-abcdef/);return true;}
  );
 }finally{delete process.env.POCKO_TEST_SECRET_KEY;}
});

test("an error event is a failure and silence is stopped with a clear message",async()=>{
 await assert.rejects(executeProvider(process.execPath,["-e",'console.log(JSON.stringify({type:"error",error:{message:"Free usage limit reached"}}))'],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal}),/Free usage limit reached/);
 const started=Date.now();
 await assert.rejects(executeProvider(process.execPath,["-e","setInterval(()=>{},1000)"],{cwd:tmpdir(),env:process.env,signal:new AbortController().signal,idleTimeoutMs:300}),/stopped responding: no output/);
 assert.ok(Date.now()-started<15000,"the idle stop is timely");
});

const fileSeen=async(path:string)=>{try{await access(path);return true;}catch{return false;}};

test("OpenCode and Gemini read their account from a file and never run a login probe",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-files-"));const home=join(dir,"home"),bin=join(dir,"bin");
 await mkdir(home,{recursive:true});await mkdir(bin,{recursive:true});
 const marker=join(dir,"login-probe");
 const script="#!/bin/sh\ncase \"$1\" in login|auth) touch \""+marker+"\" ;; esac\nexit 1\n";
 for(const name of ["opencode","gemini"]){await writeFile(join(bin,name),script);await chmod(join(bin,name),0o755);}
 const before={PATH:process.env.PATH,HOME:process.env.HOME,XDG:process.env.XDG_DATA_HOME,KEY:process.env.GEMINI_API_KEY};
 process.env.PATH=bin+":"+before.PATH;process.env.HOME=home;delete process.env.XDG_DATA_HOME;delete process.env.GEMINI_API_KEY;
 try{
  const providers=new SubscriptionProviders();
  await providers.status(true);
  const deadline=Date.now()+8000;let rows:any[]=[];
  while(Date.now()<deadline){
   rows=await providers.status(true);
   if(rows.find(r=>r.id==="opencode")?.signInKnown&&rows.find(r=>r.id==="gemini")?.signInKnown)break;
   await new Promise(r=>setTimeout(r,100));
  }
  const opencode=rows.find(r=>r.id==="opencode"),gemini=rows.find(r=>r.id==="gemini");
  // A file is the whole answer, so a missing file is signed out, not unknown.
  assert.equal(opencode.installed,true);assert.equal(opencode.signInKnown,true);assert.equal(opencode.authenticated,false);
  assert.equal(gemini.installed,true);assert.equal(gemini.signInKnown,true);assert.equal(gemini.authenticated,false);
  assert.equal(await fileSeen(marker),false,"neither CLI was started for a login probe");
 }finally{
  process.env.PATH=before.PATH;if(before.HOME===undefined)delete process.env.HOME;else process.env.HOME=before.HOME;
  if(before.XDG===undefined)delete process.env.XDG_DATA_HOME;else process.env.XDG_DATA_HOME=before.XDG;
  if(before.KEY===undefined)delete process.env.GEMINI_API_KEY;else process.env.GEMINI_API_KEY=before.KEY;
  await rm(dir,{recursive:true,force:true});
 }
});

test("a slow CLI does not hold another provider's sign-in answer",{skip:process.platform==="win32"},async()=>{
 const dir=await mkdtemp(join(tmpdir(),"pocko-slow-"));const bin=join(dir,"bin");
 await mkdir(bin,{recursive:true});
 await writeFile(join(bin,"codex"),"#!/bin/sh\nsleep 30\n");await chmod(join(bin,"codex"),0o755);
 await writeFile(join(bin,"claude"),"#!/bin/sh\ncase \"$1\" in auth) echo \"Signed in as dev@example.com\";; --version) echo \"1.2.3\";; esac\nexit 0\n");await chmod(join(bin,"claude"),0o755);
 const before=process.env.PATH;process.env.PATH=bin+":"+before;
 try{
  const providers=new SubscriptionProviders();await providers.status(true);
  const start=Date.now();let claude:any=null,codexKnown:boolean|null=null;
  while(Date.now()-start<6000){
   const rows=await providers.status(true);
   claude=rows.find(r=>r.id==="claude");const codex=rows.find(r=>r.id==="codex");
   if(claude?.signInKnown){codexKnown=!!codex?.signInKnown;break;}
   await new Promise(r=>setTimeout(r,100));
  }
  // Claude's answer arrives while Codex is still inside its slow probe.
  assert.equal(claude?.signInKnown,true);assert.equal(claude?.authenticated,true);
  assert.equal(codexKnown,false,"the hung CLI is still unknown, not signed out");
 }finally{process.env.PATH=before;await rm(dir,{recursive:true,force:true});}
});
