import type {Effort} from "./storage.js";
import { spawn, type ChildProcess } from "node:child_process";
import { randomUUID, randomBytes, timingSafeEqual, createHash } from "node:crypto";
import { mkdir, writeFile, rm, readFile, chmod, access } from "node:fs/promises";
import { readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { tmpdir, homedir } from "node:os";
import type { Express } from "express";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import type { Processes } from "./processes.js";
import type { Terminals } from "./terminals.js";
import { Value } from "typebox/value";
import { catalogFor, discoverModels, type ModelCatalog } from "./provider-models.js";
import { readUsage, type ProviderUsage } from "./provider-usage.js";

export const providerCatalog = [
 { id:"codex", name:"ChatGPT", command:"codex", install:"npm install -g @openai/codex", login:"codex login --device-auth", docs:"https://developers.openai.com/codex/cli", supported:true, interactive:false },
 { id:"claude", name:"Claude", command:"claude", install:"npm install -g @anthropic-ai/claude-code", login:"claude auth login", docs:"https://code.claude.com/docs/en/authentication", supported:true, interactive:true },
 { id:"opencode", name:"OpenCode", command:"opencode", install:"npm install -g opencode-ai", login:"opencode auth login", docs:"https://opencode.ai/docs/cli/", supported:true, interactive:true },
 { id:"gemini", name:"Gemini", command:"gemini", install:"npm install -g @google/gemini-cli", login:"gemini", docs:"https://geminicli.com/docs/get-started/authentication/", supported:true, interactive:true },
 { id:"grok", name:"Grok", command:"grok", install:"mkdir -p \"$HOME/.local/bin\" && ARCH=$(uname -m) && case \"$ARCH\" in aarch64|arm64) A=aarch64 ;; *) A=x86_64 ;; esac && curl -fsSL \"https://x.ai/cli/grok-1.0.22-linux-$A\" -o \"$HOME/.local/bin/grok\" && chmod +x \"$HOME/.local/bin/grok\"", login:"grok --no-auto-update login", docs:"https://x.ai/cli", supported:true, interactive:false },
 { id:"cursor", name:"Cursor", command:"cursor-agent", install:"mkdir -p \"$HOME/.local/bin\" && curl -fsSL https://cursor.com/install -fsS | bash", login:"cursor-agent login", docs:"https://cursor.com/docs/cli/overview", supported:true, interactive:true },
] as const;

/** One provider of the catalogue, in the shape a caller reads it. */
export type ProviderEntry = { readonly id:string; readonly name:string; readonly command:string; readonly install:string; readonly login:string; readonly docs:string; readonly supported:boolean; readonly reason?:string; readonly interactive:boolean };

/**
 * Providers that run without an account.
 *
 * OpenCode serves free models to anyone, so signing in is a choice there and not a step. Every
 * other provider hands out nothing until the owner has signed in with the vendor.
 */
export const FREE_TIER_PROVIDERS = new Set<string>(["opencode"]);
export type ExecutionProvider = "byok" | typeof providerCatalog[number]["id"];
export function provider(id: string) {const p=(providerCatalog as readonly ProviderEntry[]).find(p=>p.id===id);if(!p)throw Error("Unknown subscription provider");return p;}

/**
 * The command that installs a vendor's CLI.
 *
 * npm takes flags that quieten its output. A vendor's own installer does not.
 *
 * The CLI is installed into `$HOME/.local`, which is the app's own storage, and not into the
 * runtime image. The runtime is unpacked again under a new name whenever the app is updated, so a
 * CLI that lived in it would be gone after the next update, and every old runtime would keep
 * taking up the phone's storage.
 */
export function installCommand(p:{install:string}) {
  if (!p.install.startsWith("npm install")) return p.install;
  return p.install.replace("npm install -g", 'npm install -g --prefix "$HOME/.local"') + " --no-fund --no-audit --loglevel=http";
}

/** The environment a vendor CLI runs in. The login terminal uses the same HOME and PATH. */
export function vendorEnv():NodeJS.ProcessEnv{return {...process.env,HOME:process.env.HOME||homedir(),PATH:`${process.env.PATH??""}:${join(process.env.HOME||homedir(),".local","bin")}`};}

async function probe(command:string,args:string[],timeout=25000,env?:NodeJS.ProcessEnv):Promise<{code:number|null;stdout:string;stderr:string;text:string;timedOut:boolean}>{
 return new Promise(resolve=>{
  const child=spawn(command,args,{stdio:["ignore","pipe","pipe"],env:env??vendorEnv()});
  let stdout="",stderr="",text="";
  child.stdout.on("data",(b:Buffer)=>{const s=b.toString();stdout=(stdout+s).slice(-8000);text=(text+s).slice(-8000);});
  child.stderr.on("data",(b:Buffer)=>{const s=b.toString();stderr=(stderr+s).slice(-8000);text=(text+s).slice(-8000);});
  let timedOut=false;
  const timer=setTimeout(()=>{timedOut=true;try{child.kill();}catch{};resolve({code:null,stdout,stderr,text,timedOut:true});},timeout);
  child.once("error",()=>{clearTimeout(timer);resolve({code:null,stdout,stderr,text,timedOut});});
  child.once("close",code=>{clearTimeout(timer);resolve({code,stdout,stderr,text,timedOut});});
 });
}

/** Extracts a clean CLI version string, ignoring stderr warnings such as PRoot arg0 notices. */
export function parseCliVersion(stdout:string,stderr=""):string{
 const strip=(s:string)=>s.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g,"");
 const isNoise=(line:string)=>/^(?:warning|warn|error|err|notice|deprecated|proot)\b/i.test(line);
 const pick=(source:string)=>{
  const lines=strip(source).split(/\r?\n/).map(l=>l.trim()).filter(l=>l&&!isNoise(l));
  const semver=lines.find(l=>/\bv?\d+\.\d+(?:\.\d+)?/.test(l));
  if(semver)return semver.slice(0,60);
  return "";
 };
 return pick(stdout)||pick(stderr);
}

/**
 * What a CLI's output says about a signed-in account.
 *
 * A vendor CLI prints the account it is signed in to, or that no account is signed in. Anything
 * else is unknown, and unknown is not the same as signed out.
 */
export function signedInFromOutput(text:string):boolean|null{
 const clean=text.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g,"").trim();
 if(!clean)return null;
 if(/not (?:signed|logged) ?in|signed out|logged out|no (?:active )?(?:account|credentials)|login required|please (?:log|sign) in/i.test(clean))return false;
 if(/(?:signed|logged) in|account|token|[\w.+-]+@[\w.-]+\.[a-z]{2,}/i.test(clean))return true;
 return null;
}

/**
 * The directories a vendor CLI may keep its account in.
 *
 * The backend and the sign-in terminal can be started with different HOME values, and the phone
 * runtime keeps its own home under /root or /home. An account saved in any of them is the owner's
 * account, so every plausible home is looked in instead of only the one this process was given.
 */
function homeDirs(): string[] {
  const dirs: string[] = [];
  const add = (value?: string) => {
    const clean = (value ?? "").trim();
    if (clean && !dirs.includes(clean)) dirs.push(clean);
  };
  add(process.env.GEMINI_CLI_HOME);
  add(process.env.HOME);
  add(homedir());
  add("/root");
  try {
    for (const name of readdirSync("/home")) add(join("/home", name));
  } catch {}
  return dirs;
}

/** The places a Gemini CLI account can be saved in. */
function geminiConfigDirs(): string[] {
  const dirs: string[] = [];
  const add = (value: string) => {
    if (value && !dirs.includes(value)) dirs.push(value);
  };
  for (const home of homeDirs()) {
    add(join(home, ".gemini"));
    add(join(home, ".config", "gemini"));
  }
  const xdg = (process.env.XDG_CONFIG_HOME ?? "").trim();
  if (xdg) add(join(xdg, "gemini"));
  return dirs;
}

/** The Gemini CLI's stored API key: the environment first, then the key files its homes hold. */
export async function geminiApiKey():Promise<string>{
 const fromEnv=process.env.GEMINI_API_KEY?.trim();if(fromEnv)return fromEnv;
 for(const dir of geminiConfigDirs()){
  try{const body=await readFile(join(dir,".env"),"utf8");const match=/^\s*GEMINI_API_KEY\s*=\s*["']?([^"'\s]+)["']?\s*$/m.exec(body);if(match?.[1])return match[1];}catch{}
 }
 return "";
}

/**
 * The arguments that name a Gemini model.
 *
 * `auto` is a model name the Gemini CLI knows: it chooses a model for each task instead of running
 * one for the whole session. It is also the CLI's own default, but naming it keeps the owner's
 * choice in the command. A named model is passed exactly as the owner chose it.
 */
export function geminiModelArgs(model?:string):string[]{
 return !model||model==="default"?[]:["--model",model];
}

/**
 * Where the OpenCode CLI keeps the accounts it was given.
 *
 * The documented path is `$XDG_DATA_HOME/opencode/auth.json`, and a runtime that was started
 * without XDG_DATA_HOME keeps it under `~/.local/share`. Every plausible home is listed, and the
 * first file that exists is the one that is read.
 */
function openCodeAccountsPaths():string[]{
 const paths:string[]=[];
 const add=(value:string)=>{if(value&&!paths.includes(value))paths.push(value);};
 const xdg=(process.env.XDG_DATA_HOME??"").trim();
 if(xdg)add(join(xdg,"opencode","auth.json"));
 for(const home of homeDirs()){add(join(home,".local","share","opencode","auth.json"));add(join(home,".config","opencode","auth.json"));}
 return paths;
}

/** The first OpenCode account file that exists, if any. */
async function openCodeAccountsFile():Promise<string|null>{
 for(const path of openCodeAccountsPaths()){try{await access(path);return path;}catch{}}
 return null;
}

/**
 * Why an OpenRouter key is recognised.
 *
 * OpenRouter's keys start with `sk-or-v1-`. A key that does not is a copy error, and it is refused
 * with the place to get the right one instead of being saved and failing on the first task.
 */
export function looksLikeOpenRouterKey(key:string):boolean{
 return /^sk-or-v1-[A-Za-z0-9_-]{8,}$/u.test((key||"").trim());
}

/** The OpenRouter key OpenCode holds: the environment first, then its own account file. */
export async function openRouterKey():Promise<string>{
 const fromEnv=process.env.OPENROUTER_API_KEY?.trim();if(fromEnv)return fromEnv;
 const path=await openCodeAccountsFile();if(!path)return "";
 try{const accounts=JSON.parse(await readFile(path,"utf8"));const key=accounts?.openrouter?.key;return typeof key==="string"?key.trim():"";}catch{}
 return "";
}

/**
 * Stores an OpenRouter key in the OpenCode CLI's own account file.
 *
 * The key is the owner's, and the vendor's CLI is where the vendor expects it. It is written with
 * owner-only permissions, and every other account in the file is kept as it was.
 */
export async function saveOpenRouterKey(key:string):Promise<void>{
 const clean=(key||"").trim();
 if(!looksLikeOpenRouterKey(clean))throw Error("That is not an OpenRouter key. Copy the key that starts with sk-or-v1- from openrouter.ai/settings/keys and paste it again.");
 const path=(await openCodeAccountsFile())??openCodeAccountsPaths()[0]!;await mkdir(dirname(path),{recursive:true,mode:0o700});
 let accounts:Record<string,any>={};
 try{const body=JSON.parse(await readFile(path,"utf8"));if(body&&typeof body==="object"&&!Array.isArray(body))accounts=body;}catch{}
 accounts.openrouter={...(accounts.openrouter??{}),type:"api",key:clean};
 await writeFile(path,JSON.stringify(accounts),{mode:0o600});
 try{await chmod(path,0o600);}catch{}
}

/**
 * Whether an OpenCode account file holds a usable account.
 *
 * A free OpenCode install has no file at all. Any saved account counts: an OAuth token from a
 * vendor, or an API key such as the OpenRouter one. The free models run without either.
 */
export function openCodeSignedIn(accounts:any):boolean{
 if(!accounts||typeof accounts!=="object")return false;
 return Object.values(accounts).some((value:any)=>(value?.type==="oauth"&&!!(value?.refresh||value?.access))||(value?.type==="api"&&!!value?.key));
}

/**
 * Whether the Gemini CLI can run on this phone.
 *
 * The CLI accepts two ways in. A Google sign-in leaves a refresh token in `oauth_creds.json`; an
 * API key is chosen in `settings.json` and stored in the environment or the CLI's `.env`. Both are
 * a working account, so both are read, in every home the CLI may have used.
 */
export async function geminiAuthenticated(key?:string):Promise<boolean>{
 let oauth=false,selected="";
 for(const dir of geminiConfigDirs()){
  if(!oauth)try{const credentials=JSON.parse(await readFile(join(dir,"oauth_creds.json"),"utf8"));if(credentials?.refresh_token)oauth=true;}catch{}
  if(!selected)try{const settings=JSON.parse(await readFile(join(dir,"settings.json"),"utf8"));selected=String(settings?.selectedAuthType??settings?.security?.auth?.selectedType??"");}catch{}
 }
 if(oauth)return true;
 const stored=key?.trim()||await geminiApiKey();
 if(stored&&(!selected||/api[-_]?key/i.test(selected)))return true;
 return false;
}

/**
 * Where a command lives, found without running it.
 *
 * A vendor CLI can take many seconds to answer `--version` on a phone, and a runtime that was
 * just started takes longer still. Asking the shell where the file is answers the question of
 * whether the CLI is installed without paying for a start-up at all.
 *
 * A vendor's own installer puts its CLI in `~/.local/bin`, which the runtime's PATH carries, so
 * that directory is asked for as well.
 */
async function which(command:string):Promise<string|null>{
  const result=await probe("bash",["-c",`PATH="$PATH:$HOME/.local/bin:$HOME/bin" command -v ${command}`],5000);
  const path=result.text.trim().split("\n")[0]?.trim();
  return result.code===0&&path?path:null;
}

/** The vendor CLI owns login and token refresh. No vendor credentials are imported. */
export class SubscriptionProviders {
 constructor(private launcher:(command:string)=>{command:string;args:string[]} = command=>({command,args:[]})) {}
 private base="http://127.0.0.1:8787";
 private apiToken="";
 private root="";
 private runs=new Map<string,{secret:string;tools:AgentTool<any>[];signal:AbortSignal;onActivity?:(event:any)=>void}>();
 private catalogs=new Map<string,{catalog:ModelCatalog;at:number}>();
 private usages=new Map<string,{usage:ProviderUsage;at:number}>();
 private refreshing=new Map<string,Promise<void>>();
 private statusCache:{value:any[];at:number}|null=null;
 private statusReading:Promise<any[]>|null=null;
 /** What the last reading said about each provider's sign-in and version. */
 private authState=new Map<string,boolean|null>();
 private versionState=new Map<string,string>();
 configure(base:string,token:string,root?:string){this.base=base;this.apiToken=token;if(root)this.root=root;}
 /** The model list to show for a provider: the CLI's own list once it has answered, else the shipped one. */
 private catalog(id:string){const cached=this.catalogs.get(id);return cached?cached.catalog:catalogFor(id,null);}
 /** Asks a provider's CLI which models it can run, and keeps the answer for a few minutes. */
 private refreshCatalog(id:string,force=false):Promise<void>{
  const running=this.refreshing.get(id);if(running)return running;
  const cached=this.catalogs.get(id);if(!force&&cached&&Date.now()-cached.at<300000)return Promise.resolve();
  const p=provider(id);if(!p.supported)return Promise.resolve();
  const work=(async()=>{try{const openrouter=id==="opencode"&&!!(await openRouterKey());const discovered=await discoverModels(id,{command:p.command,cwd:this.root||process.cwd(),env:process.env});this.catalogs.set(id,{catalog:catalogFor(id,discovered,{openrouter}),at:Date.now()});}catch{}finally{this.refreshing.delete(id);}})();
  this.refreshing.set(id,work);return work;
 }
 /** The models a provider can run. A caller that wants fresh ones asks the CLI again. */
 async models(id:string,refresh=false){if(refresh)await this.refreshCatalog(id,true);else void this.refreshCatalog(id);return this.catalog(id);}
 /**
  * The names a provider and a model are shown by.
  *
  * A menu that shows these cannot show a raw identifier while it waits for the provider list, so the
  * names travel with the state instead of being fetched again.
  */
 describe(providerId:string,modelId:string){if(!providerId||providerId==="byok")return {providerId:"byok",providerName:"",modelId:modelId||"",modelName:modelId||"Default"};const p=providerCatalog.find(x=>x.id===providerId);const catalog=this.catalog(providerId);const model=catalog.models.find(m=>m.id===modelId);return {providerId,providerName:p?.name||providerId,modelId:modelId||"",modelName:model?.name||modelId||""};}
 /**
  * The plan limits a provider reports.
  *
  * The reading is kept for a couple of minutes, so opening the screen does not start the provider's
  * CLI over and over.
  */
 async usage(id:string,refresh=false):Promise<ProviderUsage>{
  const cached=this.usages.get(id);
  if(!refresh&&cached&&Date.now()-cached.at<120000)return cached.usage;
  const p=provider(id);
  const usage=await readUsage(p.id,p.name,{command:p.command,cwd:this.root||process.cwd(),env:process.env});
  this.usages.set(id,{usage,at:Date.now()});
  return usage;
 }
 async status(refresh=false){
  const cached=this.statusCache;
  if(!refresh&&cached&&Date.now()-cached.at<60000)return cached.value;
  // A reading of a moment ago is better than a wait, so it is served while a fresh one is asked for.
  if(!refresh&&cached){void this.refreshStatus();return cached.value;}
  // Nothing is known yet. Whether a CLI is installed is found without starting it, so the screen
  // gets that answer at once, and the sign-in and the version are asked for behind it.
  const quick=await this.quickStatus();
  this.statusCache={value:quick,at:Date.now()};
  void this.refreshStatus();
  return quick;
 }
 /** Forgets the reading, so the next caller gets a fresh one. */
 invalidateStatus(){this.statusCache=null;}
 /** One provider's row, in the shape the app reads it. */
 private row(p:ProviderEntry,installed:boolean,authenticated:boolean|null,version:string,openrouter=false){
  const catalog=this.catalog(p.id);
  // The sign-in state is only known once the CLI has answered. The app says so rather than
  // claiming that a provider is signed out when nobody has asked it yet.
  const signInKnown=!installed||authenticated!==null;
  return {...p,installed,authenticated,signInKnown,signInRequired:!FREE_TIER_PROVIDERS.has(p.id),version,models:catalog.models,modelSource:catalog.source,openrouterConfigured:p.id==="opencode"?openrouter:false,note:FREE_TIER_PROVIDERS.has(p.id)?"Its free models run without an account. Signing in adds the models your plan includes.":"Install and sign in on this phone. A subscription does not automatically include API access; the vendor determines eligibility and usage."};
 }
 /**
  * Whether one provider is signed in.
  *
  * A CLI that does not answer, or answers without saying anything about an account, gives `null`
  * (unknown). The screen says "checking" for that, so a slow phone is never called signed out.
  * Only the vendor's own words about a missing account count as signed out.
  */
 private async authFor(p:ProviderEntry):Promise<boolean|null>{
  if(p.id==="gemini"){
   if(await geminiAuthenticated())return true;
   // A stored account is not the only way in: a CLI that lists its models has a working account,
   // whatever home it stored the sign-in in.
   const listing=await probe(p.command,["--list-models"],20000);
   if(listing.code===0&&/^\S+/m.test(listing.text)&&!/not (?:signed|logged)/i.test(listing.text))return true;
   return false;
  }
  // OpenCode and Gemini keep their account in a file, so that file is the whole answer. Starting
  // their CLI would only add a wait, and a free OpenCode install has no file and is signed out.
  if(p.id==="opencode"){const path=await openCodeAccountsFile();if(!path)return false;try{return openCodeSignedIn(JSON.parse(await readFile(path,"utf8")));}catch{return false;}}
  // A vendor's status command has more than one spelling across releases. The first spelling that
  // says something about an account is the answer; silence is still unknown, not signed out.
  const spellings=p.id==="codex"?[["login","status"]]:p.id==="claude"?[["auth","status"]]:[["login","status"],["status"]];
  for(const authArgs of spellings){
   // A vendor CLI can hang on a phone. A short limit keeps one provider from holding the list.
   const answer=await probe(p.command,authArgs,8000);
   if(answer.code===0)return true;
   const stated=signedInFromOutput(answer.text);
   if(stated!==null)return stated;
  }
  return null;
 }
 /** Whether each CLI is installed, found without starting any of them. */
 private async quickStatus():Promise<any[]>{
  const paths=await Promise.all(providerCatalog.map(p=>p.supported?which(p.command):Promise.resolve(null)));
  const openrouter=!!(await openRouterKey());
  return providerCatalog.map((p,i)=>this.row(p,paths[i]!==null,this.authState.get(p.id)??null,this.versionState.get(p.id)??"",openrouter));
 }
 /** Asks every provider's CLI about itself, and keeps the answer for a minute. */
 private async refreshStatus():Promise<any[]>{
  const running=this.statusReading;
  if(running)return running;
  const work=(async()=>{
   try{
    const paths=await Promise.all(providerCatalog.map(p=>p.supported?which(p.command):Promise.resolve(null)));
    const openrouter=!!(await openRouterKey());
    const value=await Promise.all(providerCatalog.map(async (p,i)=>{
     const installed=paths[i]!==null;
     let authenticated=this.authState.get(p.id)??null;
     let version=this.versionState.get(p.id)??"";
     if(installed){
      // The version and the sign-in are asked of at the same time, so a provider takes half as long.
      // Each answer is kept the moment it arrives, so the next reading shows it even while a
      // slower provider is still thinking.
      const authReading=this.authFor(p).then(auth=>{if(auth!==null)this.authState.set(p.id,auth);});
      const versionReading=probe(p.command,["--version"],8000).then(v=>{const text=parseCliVersion(v.stdout,v.stderr);if(text)this.versionState.set(p.id,text);});
      await Promise.all([authReading,versionReading]);
      authenticated=this.authState.get(p.id)??null;
      version=this.versionState.get(p.id)??"";
      void this.refreshCatalog(p.id);
     }
     return this.row(p,installed,authenticated,version,openrouter);
    }));
    this.statusCache={value,at:Date.now()};
    return value;
   }finally{this.statusReading=null;}
  })();
  this.statusReading=work;
  return work;
 }
 async bridge(id:string,secret:string,operation:string,input:any){const run=this.runs.get(id);if(!run||!timingSafeEqual(createHash("sha256").update(secret).digest(),createHash("sha256").update(run.secret).digest()))throw Error("Provider tool session expired or unauthorized");if(run.signal.aborted)throw Error("Provider task cancelled");if(operation==="list")return {tools:run.tools.map(t=>({name:t.name,description:t.description,inputSchema:t.parameters}))};if(operation!=="call")throw Error("Unknown provider bridge operation");const tool=run.tools.find(t=>t.name===input?.name);if(!tool)throw Error("Unknown provider tool");if(!Value.Check(tool.parameters,input.arguments||{}))throw Error("Invalid provider tool arguments");const callId=randomUUID();run.onActivity?.({type:"tool_execution_start",toolCallId:callId,toolName:tool.name,args:input.arguments||{}});try{const result=await tool.execute(callId,input.arguments||{},run.signal);run.onActivity?.({type:"tool_execution_end",toolCallId:callId,toolName:tool.name,result,isError:!!(result as any).isError});return result;}catch(error){run.onActivity?.({type:"tool_execution_end",toolCallId:callId,toolName:tool.name,result:"Tool failed",isError:true});throw error;}}
 async run(id:string,options:{effort?:Effort;cwd:string;prompt:string;model?:string;tools:AgentTool<any>[];signal:AbortSignal;onText?:(text:string)=>void;onActivity?:(event:any)=>void}){
  const p=provider(id);if(!p.supported)throw Error(p.reason);if(options.signal.aborted)throw Error("Cancelled");
  const runId=randomUUID(),secret=randomBytes(32).toString("hex"),directory=join(tmpdir(),"pockobots-provider-"+runId);await mkdir(directory,{recursive:true,mode:0o700});
  this.runs.set(runId,{secret,tools:options.tools,signal:options.signal,onActivity:options.onActivity});
  try{
   const helper=join(directory,"bridge.cjs"),configPath=join(directory,"mcp.json");await writeFile(helper,bridgeSource,{mode:0o600});
   const environment={POCKO_PROVIDER_API:this.base,POCKO_PROVIDER_RUN:runId,POCKO_PROVIDER_BRIDGE_TOKEN:secret,POCKO_PROVIDER_API_TOKEN:this.apiToken};const mcp={command:process.execPath,args:[helper],env:environment};
   await writeFile(configPath,JSON.stringify({mcpServers:{pockobots:mcp}}),{mode:0o600});
   const env:NodeJS.ProcessEnv={...process.env,...environment,NO_COLOR:"1"};let args:string[]=[];const model=options.model&&options.model!=="default"?options.model:undefined;
   if(id==="codex"){args=["exec",...(options.effort?["-c",`model_reasoning_effort=${JSON.stringify(options.effort==="max"?"xhigh":options.effort)}`]:[]),"--json","--skip-git-repo-check","--dangerously-bypass-approvals-and-sandbox","-c",`mcp_servers.pockobots.command=${JSON.stringify(process.execPath)}`,"-c",`mcp_servers.pockobots.args=${JSON.stringify([helper])}`,"-c",`mcp_servers.pockobots.env_vars=${JSON.stringify(Object.keys(environment))}`,"-c","mcp_servers.pockobots.tool_timeout_sec=600",...(model?["--model",model]:[]),"-"];}
   if(id==="claude")args=["-p",...(options.effort?["--effort",options.effort==="xhigh"?"high":options.effort]:[]),"--output-format","stream-json","--verbose","--allowedTools","Bash,Read,Edit,Write,Glob,Grep,mcp__pockobots__*","--mcp-config",configPath,...(model?["--model",model]:[])];
   if(id==="opencode"){const openrouter=await openRouterKey();if(openrouter)env.OPENROUTER_API_KEY=openrouter;
    // OpenRouter's key is the owner's, so it is read from the OpenCode account file at run time and
    // is never copied into the app's settings. Auto Code is not in OpenCode's preloaded list, so it
    // is declared the way OpenCode documents a model of its own.
    const openCodeConfig:any={permission:"allow",mcp:{pockobots:{type:"local",command:[process.execPath,helper],environment,enabled:true,timeout:600000}}};
    if(openrouter)openCodeConfig.provider={openrouter:{models:{"openrouter/auto-code":{}}}};
    env.OPENCODE_CONFIG_CONTENT=JSON.stringify(openCodeConfig);
    // OpenCode 1 takes the effort as `--variant`; OpenCode 2 puts it in the model name as `#variant`.
    // A CLI that has not said its version gets no flag, rather than one it may refuse.
    let chosen=model,variantArgs:string[]=[];
    if(options.effort){
     const reported=this.versionState.get("opencode")||(await probe(p.command,["--version"],8000)).text.trim();
     const major=Number.parseInt(/(\d+)/.exec(reported)?.[1]??"",10);
     // OpenCode 2 carries the effort in the model name; OpenCode 1 takes `--variant`.
     // A CLI that has not said its version yet is treated as 1.x, where --variant is the flag.
     if(major>=2){if(model)chosen=model+"#"+options.effort;}
     else variantArgs=["--variant",options.effort];
    }
    args=["run","--format","json",...variantArgs,...(chosen?["--model",chosen]:[]),"--",options.prompt];}
   // Gemini is signed in by OAuth or by an API key. A key that the CLI stored is given to it here.
   if(id==="gemini"&&!env.GEMINI_API_KEY){const stored=await geminiApiKey();if(stored)env.GEMINI_API_KEY=stored;}
   if(id==="gemini"){const config=join(directory,"gemini.json");await writeFile(config,JSON.stringify({mcpServers:{pockobots:{...mcp,timeout:600000,trust:true}}}),{mode:0o600});env.GEMINI_CLI_SYSTEM_SETTINGS_PATH=config;args=["--prompt",options.prompt,"--output-format","stream-json","--approval-mode","yolo",...geminiModelArgs(options.model)];}
   if(id==="grok")args=["--no-auto-update","agent","--single",options.prompt,"--output-format","streaming-json","--always-approve",...(model?["--model",model]:[])];
   if(id==="cursor")args=["-p",options.prompt,"--output-format","text","--force",...(model?["--model",model]:[])];
   const launcher=this.launcher(p.command); return await executeProvider(launcher.command,[...launcher.args,...args],{cwd:options.cwd,env,prompt:["codex","claude"].includes(id)?options.prompt:undefined,signal:options.signal,onText:options.onText,onActivity:options.onActivity,
    // A free model that stops answering is stopped after a few minutes, not after an hour of silence.
    idleTimeoutMs:id==="opencode"?240000:600000});
  }finally{this.runs.delete(runId);await rm(directory,{recursive:true,force:true});}
 }
}

/** Extract assistant prose separately from structured progress events. */
export function providerText(event:any):string|undefined {
 if(event.type==="result"&&typeof event.result==="string")return event.result;
 if(event.type==="item.completed"&&event.item?.type==="agent_message")return event.item.text;
 if(event.type==="text"&&typeof event.part?.text==="string")return event.part.text;
 if(event.type==="message"&&event.role==="assistant"&&typeof event.content==="string")return event.content;
 if(event.type==="assistant"&&Array.isArray(event.message?.content))return event.message.content.filter((p:any)=>p.type==="text").map((p:any)=>p.text).join("\n");
 // An Agent Client Protocol agent, such as the Grok CLI, reports what it said as a session update.
 if(event.sessionUpdate==="agent_message_chunk"&&typeof event.content?.text==="string")return event.content.text;
 return undefined;
}
/** Accept only structured vendor activity, not arbitrary stderr or an invented thought stream. */
export function providerActivity(event:any):any[]{
 if(event.sessionUpdate==="agent_thought_chunk"&&typeof event.content?.text==="string")return [{type:"thinking",id:event.toolCallId||"",text:event.content.text}];
 if(event.sessionUpdate==="tool_call")return [{type:"tool_execution_start",toolCallId:event.toolCallId,toolName:event.title||"tool",args:event.rawInput||{},result:"",isError:false}];
 if(event.sessionUpdate==="tool_call_update"&&(event.status==="completed"||event.status==="failed"))return [{type:"tool_execution_end",toolCallId:event.toolCallId,toolName:event.title||"tool",result:event.content||"",isError:event.status==="failed"}];
 const item=event.item;
 if(item&&["item.started","item.updated","item.completed"].includes(event.type)){
  if(item.type==="reasoning"&&typeof item.text==="string")return [{type:"thinking",id:item.id,text:item.text}];
  if(item.type==="command_execution"&&typeof item.command==="string")return [{type:event.type==="item.completed"?"tool_execution_end":"tool_execution_start",toolCallId:item.id,toolName:"bash",args:{command:item.command},result:item.aggregated_output,isError:item.exit_code!=null&&item.exit_code!==0}];
 }
 if(event.type==="assistant"&&Array.isArray(event.message?.content))return event.message.content.flatMap((part:any)=>part.type==="thinking"&&typeof part.thinking==="string"?[{type:"thinking",id:event.message.id,text:part.thinking}]:part.type==="tool_use"&&!String(part.name).startsWith("mcp__pockobots__")?[{type:"tool_execution_start",toolCallId:part.id,toolName:part.name,args:part.input}]:[]);
 if(event.type==="user"&&Array.isArray(event.message?.content))return event.message.content.filter((part:any)=>part.type==="tool_result").map((part:any)=>({type:"tool_execution_end",toolCallId:part.tool_use_id,result:part.content,isError:part.is_error===true}));
 return [];
}
/** A short, redacted excerpt of what a CLI printed, for an error the owner can act on. */
export function redactedExcerpt(text:string,env?:NodeJS.ProcessEnv):string{
 let clean=text.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g,"").replace(/\s+/g," ").trim();
 if(!clean)return "";
 for(const [name,value] of Object.entries(env??{})){if(!value||value.length<8)continue;if(!/(KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL|AUTH)/i.test(name))continue;clean=clean.split(value).join("[redacted]");}
 return clean.replace(/\b(?:sk|rk|pk|ghp|gho|ghu|xai|xoxb|gsk)-[A-Za-z0-9_-]{4,}\b/g,"[redacted]").replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]{4,}/gi,"$1[redacted]").replace(/((?:api[_-]?key|token|secret|password|authorization)\s*[:=]\s*)["']?[^\s"',;]{4,}/gi,"$1[redacted]").replace(/\b[A-Fa-f0-9]{32,}\b/g,"[redacted]").replace(/\b[A-Za-z0-9+/=_-]{40,}\b/g,"[redacted]").slice(-600);
}

export function executeProvider(command:string,args:string[],options:{cwd:string;env:NodeJS.ProcessEnv;prompt?:string;signal:AbortSignal;onText?:(text:string)=>void;onActivity?:(event:any)=>void;idleTimeoutMs?:number}):Promise<string>{
 return new Promise((resolve,reject)=>{const child=spawn(command,args,{cwd:options.cwd,env:options.env,detached:process.platform!=="win32",stdio:["pipe","pipe","pipe"]});let pending="",raw="",stderrTail="",answer="",providerFailed=false,providerError="",settled=false,stopped=false,idleStopped=false;let force:ReturnType<typeof setTimeout>|undefined;const idleTimeout=options.idleTimeoutMs??600000;let lastOutput=Date.now();
 const kill=()=>{stopped=true;try{if(child.pid&&process.platform!=="win32")process.kill(-child.pid,"SIGTERM");else child.kill();}catch{}if(!force){force=setTimeout(()=>{try{if(child.pid&&process.platform!=="win32")process.kill(-child.pid,"SIGKILL");else child.kill("SIGKILL");}catch{}},2000);force.unref();}};
 const abort=()=>kill();const timer=setTimeout(kill,3600000);timer.unref();
 // A CLI that stops printing is stuck, not working. Silence has its own limit and its own message.
 const idle=setInterval(()=>{if(Date.now()-lastOutput>idleTimeout){idleStopped=true;kill();}},1000);idle.unref();
 options.signal.addEventListener("abort",abort,{once:true});
 const accept=(line:string)=>{try{const event=JSON.parse(line);for(const activity of providerActivity(event))options.onActivity?.(activity);
   if(event.type==="error"){providerFailed=true;const message=typeof event.error==="string"?event.error:event.error?.message??event.error?.data?.message;if(message)providerError=String(message);}
   if(event.type==="turn.failed"||event.type==="result"&&(event.is_error===true||event.status==="error")){providerFailed=true;if(typeof event.result==="string"&&event.result)providerError=event.result;if(typeof event.error==="string")providerError=event.error;}
   const text=providerText(event);if(text){answer=(event.type==="message"&&event.delta===true?answer+text:text).slice(-30000);options.onText?.(answer);}}catch{}};
 child.stdout.on("data",b=>{lastOutput=Date.now();const chunk=b.toString();raw=(raw+chunk).slice(-30000);pending+=chunk;if(pending.length>2000000){pending="";kill();return;}let newline;while((newline=pending.indexOf("\n"))>=0){accept(pending.slice(0,newline));pending=pending.slice(newline+1);}});
 child.stderr.on("data",b=>{lastOutput=Date.now();stderrTail=(stderrTail+b.toString()).slice(-8000);});
 const finish=(failure?:Error)=>{if(settled)return;settled=true;clearTimeout(timer);clearInterval(idle);if(force&&!stopped)clearTimeout(force);options.signal.removeEventListener("abort",abort);if(failure)reject(failure);else if(!answer&&!providerFailed){// A CLI that answers in plain text still answered.
  const plain=raw.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g,"").trim();if(plain&&!plain.startsWith("{")&&!plain.startsWith("["))answer=plain;}if(!answer||providerFailed){const excerpt=redactedExcerpt(providerError||stderrTail||raw,options.env);reject(Error("Provider ended without a successful text result."+(excerpt?" "+excerpt:"")+" Check its account and project activity."));}else resolve(answer);};
 child.once("error",()=>finish(Error("Provider executable is unavailable. Install it in Main terminal and sign in first.")));
 child.once("close",code=>{if(pending)accept(pending);if(options.signal.aborted)return finish(Error("Provider task cancelled"));if(idleStopped)return finish(Error("Provider stopped responding: no output for "+Math.round(idleTimeout/60000)+" minutes. The task was stopped so it cannot hang silently. Try again, choose another model, or check the provider status."));if(stopped)return finish(Error("Provider task exceeded its time or output limit"));if(code!==0){const excerpt=redactedExcerpt(stderrTail||raw,options.env);return finish(Error("Provider CLI stopped ("+code+")."+(excerpt?" "+excerpt:"")+" Open its sign-in in Settings and check its account or platform compatibility."));}finish();});
 child.stdin.on("error",()=>{});child.stdin.end(options.prompt||"");if(options.signal.aborted)abort();
 });
}
export const subscriptions=new SubscriptionProviders();
/** Register after the app's existing bearer authentication middleware. */
export function registerProviderRoutes(app:Express,options:{port:number;root:string;processes:Processes;terminals:Terminals;token:string}){
 subscriptions.configure("http://127.0.0.1:"+options.port,options.token,options.root);
 const installations=new Map<string,string>();
 // One sign-in terminal per provider. Starting another for a second tap would use up one of the
 // eight terminals the phone allows for no gain.
 const logins=new Map<string,string>();
 const loginAnswer=(terminal:any,p:ProviderEntry)=>({...terminal,provider:p.id,interactive:p.interactive,login:p.login,instruction:p.interactive?"This vendor asks questions with arrow keys and Enter. Open the terminal, answer them, and come back when it says you are signed in.":"Enter the code the vendor shows on this phone. The terminal stays open until the sign-in finishes."});
 app.get("/api/providers",async(req,res)=>res.json((await subscriptions.status(req.query.refresh==="1")).map(p=>({...p,installation:options.processes.jobs.get(installations.get(p.id)||"")||null}))));
 app.get("/api/providers/:id/models",async(req,res)=>{const p=provider(req.params.id);if(!p.supported)throw Error(p.reason);res.json(await subscriptions.models(p.id,req.query.refresh==="1"));});
 app.get("/api/providers/:id/usage",async(req,res)=>{const p=provider(req.params.id);if(!p.supported)throw Error(p.reason);res.json(await subscriptions.usage(p.id,req.query.refresh==="1"));});
 // OpenRouter is an OpenCode provider: it needs an API key and nothing else, and the key is kept
 // in the OpenCode CLI's own account file.
 app.get("/api/providers/opencode/openrouter",async(req,res)=>res.json({configured:!!(await openRouterKey())}));
 app.put("/api/providers/opencode/openrouter",async(req,res)=>{await saveOpenRouterKey(String(req.body?.key??""));subscriptions.invalidateStatus();await subscriptions.models("opencode",true);res.json({configured:!!(await openRouterKey())});});
 app.post("/api/providers/:id/install",(req,res)=>{const p=provider(req.params.id);if(!p.supported)throw Error(p.reason);const current=options.processes.jobs.get(installations.get(p.id)||"");if(current?.status==="running"){res.json(current);return;}const job=options.processes.start(installCommand(p),options.root,"command",undefined,"Install "+p.name);installations.set(p.id,job.id);res.status(201).json(job);});
 app.get("/api/providers/:id/install/:job",(req,res)=>{provider(req.params.id);const job=options.processes.jobs.get(req.params.job);if(installations.get(req.params.id)!==req.params.job||!job){res.status(404).json({error:"Installation not found. Refresh the provider list."});return;}
   // The CLI is on the phone now, so the reading the app shows has to be a fresh one.
   if(job.status!=="running")subscriptions.invalidateStatus();
   res.json(job);});
 app.post("/api/providers/:id/login",(req,res)=>{const p=provider(req.params.id);if(!p.supported)throw Error(p.reason);
   // The sign-in changes the account on this phone, so the reading the screen holds is no longer true.
   subscriptions.invalidateStatus();
   const open=logins.get(p.id);
   if(open){try{const state=options.terminals.state(open);if(!state.exited){res.status(201).json(loginAnswer({id:open},p));return;}}catch{}logins.delete(p.id);}
   let terminal:{id:string};
   try{terminal=options.terminals.start(options.root);}catch(error:any){res.status(409).json({error:"Close a terminal before starting a new sign-in. "+String(error.message||error)});return;}
   options.terminals.input(terminal.id,p.login+"\n");
   logins.set(p.id,terminal.id);
   // When the login process exits, its answer is the new truth. The next reading asks the CLI again.
   const watch=setInterval(()=>{try{if(options.terminals.state(terminal.id).exited){clearInterval(watch);subscriptions.invalidateStatus();}}catch{clearInterval(watch);subscriptions.invalidateStatus();}},1500);watch.unref();
   res.status(201).json(loginAnswer(terminal,p));});
 app.post("/api/provider-tools/:run/:operation",async(req,res)=>res.json(await subscriptions.bridge(req.params.run,String(req.headers["x-provider-bridge-token"]||""),req.params.operation,req.body)));
}

const bridgeSource=String.raw`const readline=require('node:readline');const origin=process.env.POCKO_PROVIDER_API;const id=process.env.POCKO_PROVIDER_RUN;const secret=process.env.POCKO_PROVIDER_BRIDGE_TOKEN;
// Each request has a run-scoped secret in addition to the host's private API token.
async function request(operation,body){const response=await fetch(origin+'/api/provider-tools/'+id+'/'+operation,{method:'POST',headers:{'Content-Type':'application/json','X-Provider-Bridge-Token':secret,Authorization:'Bearer '+process.env.POCKO_PROVIDER_API_TOKEN},body:JSON.stringify(body),signal:AbortSignal.timeout(600000)});const result=await response.json();if(!response.ok)throw Error(result.error||'Provider tool failed');return result;}
readline.createInterface({input:process.stdin}).on('line',async line=>{let m;try{m=JSON.parse(line);if(!('id'in m))return;let result;if(m.method==='initialize')result={protocolVersion:m.params.protocolVersion,capabilities:{tools:{}},serverInfo:{name:'PockoBots tools',version:'1'}};else if(m.method==='tools/list')result=await request('list',{});else if(m.method==='tools/call')result=await request('call',m.params);else if(m.method==='ping')result={};else throw Error('Unsupported method');process.stdout.write(JSON.stringify({jsonrpc:'2.0',id:m.id,result})+'\n');}catch(e){if(m&&'id'in m)process.stdout.write(JSON.stringify({jsonrpc:'2.0',id:m.id,error:{code:-32000,message:String(e.message)}})+'\n');}});`;
