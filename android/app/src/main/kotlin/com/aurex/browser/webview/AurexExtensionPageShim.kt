package com.aurex.browser

import org.json.JSONObject

internal object AurexExtensionPageShim {
    private val HEAD_OPEN_TAG_RE = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)

    fun injectShimIntoHtml(
        rawHtml: String,
        extId: String,
        manifestJson: String,
        i18nJson: String
    ): String {
        val shimTag = "<script>" + buildExtPageShimJs(extId, manifestJson, i18nJson) + "</script>"
        val headMatch = HEAD_OPEN_TAG_RE.find(rawHtml)
        return if (headMatch != null) {
            rawHtml.substring(0, headMatch.range.last + 1) + shimTag + rawHtml.substring(headMatch.range.last + 1)
        } else {
            shimTag + rawHtml
        }
    }

    fun buildExtPageShimJs(extId: String, manifestJson: String, i18nJson: String): String {
        val qId = JSONObject.quote(extId)
        val qManifest = JSONObject.quote(manifestJson)
        val qI18n = JSONObject.quote(i18nJson)
        val qBase = JSONObject.quote("https://aurex-ext.local/$extId/")
        val qTok = JSONObject.quote(AurexExtensionEngine.BRIDGE_TOKEN)
        val dollar = "$"
        return """(function(){
            try{
                window.addEventListener('error',function(ev){try{console.error('[ExtPageError]',ev&&ev.message,ev&&ev.filename,ev&&ev.lineno);}catch(e){}});
                window.addEventListener('unhandledrejection',function(ev){try{console.error('[ExtPageReject]',ev&&ev.reason&&(ev.reason.stack||ev.reason.message||String(ev.reason)));}catch(e){}});
                var EXT_ID=$qId;
                var BASE=$qBase;
                var MANIFEST={};try{MANIFEST=JSON.parse($qManifest);}catch(e){}
                var I18N={};try{I18N=JSON.parse($qI18n);}catch(e){}
                var B=window.AurexExtBridge;
                var TOK=$qTok;
                function mkEvent(){
                    var ls=[];
                    return {
                        addListener:function(fn){if(typeof fn==='function'&&ls.indexOf(fn)<0)ls.push(fn);},
                        removeListener:function(fn){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);},
                        hasListener:function(fn){return ls.indexOf(fn)>=0;},
                        hasListeners:function(){return ls.length>0;},
                        _emit:function(){var a=arguments;ls.slice().forEach(function(fn){try{fn.apply(null,a);}catch(e){console.error('[ExtPageEvent]',e);}});}
                    };
                }
                var ports={};
                var reqCbs={};
                var reqSeq=1;
                var onMessageEv=mkEvent();
                var onConnectEv=mkEvent();
                var onStorageChangedEv=mkEvent();
                window.__axDeliverPortMsg=function(pid,msgJson){
                    try{var p=ports[pid];if(!p)return;var data=null;try{data=JSON.parse(msgJson);}catch(e){data=msgJson;}p.onMessage._emit(data,p);}catch(e){}
                };
                window.__axDeliverPortDisconnect=function(pid){
                    try{var p=ports[pid];if(!p)return;delete ports[pid];p.onDisconnect._emit(p);}catch(e){}
                };
                window.__axDeliverRuntimeMsg=function(msgJson){
                    try{var data=null;try{data=JSON.parse(msgJson);}catch(e){data=msgJson;}onMessageEv._emit(data,{id:EXT_ID,url:BASE},function(){});}catch(e){}
                };
                window.__axDeliverRuntimeReply=function(rid,respJson){
                    try{var cb=reqCbs[rid];if(!cb)return;delete reqCbs[rid];var v=undefined;if(respJson&&respJson!=='undefined'){try{v=JSON.parse(respJson);}catch(e){v=respJson;}}cb(v);}catch(e){}
                };
                function mkStorageArea(areaName){
                    var a=areaName==='sync'?'sync':'local';
                    if(areaName==='session'){
                        var smem={};
                        return {
                            get:function(keys,cb){
                                var k=keys,c=cb;
                                if(typeof keys==='function'){c=keys;k=null;}
                                var out={};
                                if(k==null){Object.keys(smem).forEach(function(key){out[key]=smem[key];});}
                                else if(typeof k==='string'){if(k in smem)out[k]=smem[k];}
                                else if(Array.isArray(k)){k.forEach(function(key){if(key in smem)out[key]=smem[key];});}
                                else if(typeof k==='object'){Object.keys(k).forEach(function(key){out[key]=(key in smem)?smem[key]:k[key];});}
                                if(typeof c==='function')setTimeout(function(){c(out);},0);
                                return Promise.resolve(out);
                            },
                            set:function(items,cb){
                                if(items&&typeof items==='object')Object.keys(items).forEach(function(key){smem[key]=items[key];});
                                if(typeof cb==='function')setTimeout(function(){cb();},0);
                                return Promise.resolve();
                            },
                            remove:function(keys,cb){
                                (Array.isArray(keys)?keys:[keys]).forEach(function(key){delete smem[key];});
                                if(typeof cb==='function')setTimeout(function(){cb();},0);
                                return Promise.resolve();
                            },
                            clear:function(cb){smem={};if(typeof cb==='function')setTimeout(function(){cb();},0);return Promise.resolve();},
                            getBytesInUse:function(keys,cb){var c=typeof keys==='function'?keys:cb;if(typeof c==='function')setTimeout(function(){c(0);},0);return Promise.resolve(0);}
                        };
                    }
                    return {
                        get:function(keys,cb){
                            var k=keys,c=cb;
                            if(typeof keys==='function'){c=keys;k=null;}
                            var out={};
                            try{
                                var kj=k==null?'':(typeof k==='string'?JSON.stringify([k]):(Array.isArray(k)?JSON.stringify(k):JSON.stringify(Object.keys(k))));
                                var raw=B&&B.storageGetArea?B.storageGetArea(TOK,EXT_ID,a,kj):(B&&B.storageGet?B.storageGet(TOK,EXT_ID,kj):'{}');
                                var parsed=JSON.parse(raw||'{}');
                                if(k&&typeof k==='object'&&!Array.isArray(k)){
                                    Object.keys(k).forEach(function(key){out[key]=(key in parsed)?parsed[key]:k[key];});
                                }else{out=parsed;}
                            }catch(e){}
                            if(typeof c==='function')setTimeout(function(){c(out);},0);
                            return Promise.resolve(out);
                        },
                        set:function(items,cb){
                            try{
                                var raw=JSON.stringify(items||{});
                                if(B&&B.storageSetArea)B.storageSetArea(TOK,EXT_ID,a,raw);
                                else if(B&&B.storageSet)B.storageSet(TOK,EXT_ID,raw);
                                var ch={};Object.keys(items||{}).forEach(function(k){ch[k]={newValue:items[k]};});
                                onStorageChangedEv._emit(ch,a);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        remove:function(keys,cb){
                            try{
                                var arr=Array.isArray(keys)?keys:[keys];
                                var s=JSON.stringify(arr);
                                if(B&&B.storageRemoveArea)B.storageRemoveArea(TOK,EXT_ID,a,s);
                                else if(B&&B.storageRemove)B.storageRemove(TOK,EXT_ID,s);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        clear:function(cb){
                            try{
                                if(B&&B.storageClearArea)B.storageClearArea(TOK,EXT_ID,a);
                                else if(B&&B.storageClear)B.storageClear(TOK,EXT_ID);
                            }catch(e){}
                            if(typeof cb==='function')setTimeout(function(){cb();},0);
                            return Promise.resolve();
                        },
                        getBytesInUse:function(keys,cb){
                            var c=typeof keys==='function'?keys:cb;
                            if(typeof c==='function')setTimeout(function(){c(0);},0);
                            return Promise.resolve(0);
                        }
                    };
                }
                function getI18nMsg(key,subs){
                    if(key==='@@ui_locale')return 'en';
                    if(key==='@@bidi_dir')return 'ltr';
                    if(key==='@@extension_id')return EXT_ID;
                    var entry=I18N[key];
                    if(!entry||!entry.message)return '';
                    var msg=String(entry.message);
                    var arr=subs==null?[]:(Array.isArray(subs)?subs:[subs]);
                    if(entry.placeholders){
                        Object.keys(entry.placeholders).forEach(function(pk){
                            var content=String((entry.placeholders[pk]&&entry.placeholders[pk].content)||'');
                            var m=content.match(/^\\$dollar(\\d+)$dollar/);
                            var rep=m?(arr[parseInt(m[1],10)-1]||''):content;
                            msg=msg.replace(new RegExp('\\$dollar'+pk+'\\$dollar','gi'),String(rep));
                        });
                    }
                    for(var i=0;i<arr.length;i++){msg=msg.replace(new RegExp('\\$dollar'+(i+1),'g'),String(arr[i]));}
                    return msg;
                }
                function sendMsgImpl(extOrMsg,maybeMsg,maybeOpts,maybeCb){
                    var msg=extOrMsg,cb=null;
                    if(typeof extOrMsg==='string'&&arguments.length>=2){msg=maybeMsg;cb=typeof maybeOpts==='function'?maybeOpts:maybeCb;}
                    else{cb=typeof maybeMsg==='function'?maybeMsg:(typeof maybeOpts==='function'?maybeOpts:maybeCb);}
                    var rid='pg_'+(reqSeq++)+'_'+Date.now();
                    return new Promise(function(resolve){
                        reqCbs[rid]=function(resp){
                            if(typeof cb==='function'){try{cb(resp);}catch(e){}}
                            resolve(resp);
                        };
                        try{
                            if(B&&B.sendRuntimeMessageAsync)B.sendRuntimeMessageAsync(TOK,EXT_ID,rid,JSON.stringify(msg==null?null:msg));
                            else if(B&&B.sendRuntimeMessage){B.sendRuntimeMessage(TOK,EXT_ID,JSON.stringify(msg==null?null:msg));reqCbs[rid](undefined);}
                        }catch(e){reqCbs[rid](undefined);}
                    });
                }
                function queryTabsImpl(q,cb){
                    var arr=[];
                    try{var raw=B&&B.tabsQuery?B.tabsQuery(TOK,JSON.stringify(q||{})):'[]';arr=JSON.parse(raw||'[]');}catch(e){arr=[];}
                    if(typeof cb==='function')setTimeout(function(){cb(arr);},0);
                    return Promise.resolve(arr);
                }
                var runtimeObj={
                    id:EXT_ID,
                    lastError:null,
                    getURL:function(p){return BASE+String(p||'').replace(/^\/+/,'');},
                    getManifest:function(){return MANIFEST;},
                    connect:function(extOrInfo,maybeInfo){
                        var info=(typeof extOrInfo==='string')?(maybeInfo||{}):(extOrInfo||{});
                        var pname=String(info.name||'options');
                        var pid='pgport_'+(reqSeq++)+'_'+Date.now();
                        var port={
                            name:pname,
                            sender:{id:EXT_ID,url:location.href},
                            onMessage:mkEvent(),
                            onDisconnect:mkEvent(),
                            postMessage:function(m){try{if(B&&B.portPostMessage)B.portPostMessage(TOK,pid,JSON.stringify(m==null?null:m));}catch(e){}},
                            disconnect:function(){try{delete ports[pid];if(B&&B.portDisconnect)B.portDisconnect(TOK,pid);}catch(e){}}
                        };
                        ports[pid]=port;
                        try{if(B&&B.portOpen)B.portOpen(TOK,EXT_ID,pid,pname);}catch(e){}
                        return port;
                    },
                    sendMessage:sendMsgImpl,
                    onMessage:onMessageEv,
                    onConnect:onConnectEv,
                    onInstalled:mkEvent(),
                    onStartup:mkEvent(),
                    getPlatformInfo:function(cb){var info={os:'android',arch:'arm64',nacl_arch:'arm'};if(typeof cb==='function')cb(info);return Promise.resolve(info);},
                    getBrowserInfo:function(cb){var info={name:'Chrome',vendor:'Google',version:${JSONObject.quote(AurexWebViewUaHelper.cachedChromeFullVer)},buildID:''};if(typeof cb==='function')cb(info);return Promise.resolve(info);},
                    getBackgroundPage:function(cb){if(typeof cb==='function')cb(null);return Promise.resolve(null);},
                    setUninstallURL:function(url,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    requestUpdateCheck:function(cb){if(typeof cb==='function')cb('no_update',{});return Promise.resolve({status:'no_update'});},
                    restart:function(){},
                    onUpdateAvailable:mkEvent(),
                    onSuspend:mkEvent(),
                    onSuspendCanceled:mkEvent(),
                    onRestartRequired:mkEvent(),
                    onMessageExternal:mkEvent(),
                    onConnectExternal:mkEvent(),
                    openOptionsPage:function(cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    reload:function(){try{location.reload();}catch(e){}}
                };
                var tabsObj={
                    query:queryTabsImpl,
                    get:function(id,cb){return queryTabsImpl({}).then(function(a){var t=a[0]||{id:id||1,url:location.href,title:document.title||'',active:true,windowId:1};if(typeof cb==='function')cb(t);return t;});},
                    getCurrent:function(cb){var t={id:1,url:location.href,title:document.title||'',active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    create:function(props,cb){var u=(props&&props.url)||'';if(u&&u.indexOf('http')!==0)u=runtimeObj.getURL(u);try{if(u&&B&&B.openTab)B.openTab(TOK,u);}catch(e){}var t={id:2,url:u,active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    update:function(id,props,cb){var t={id:id||1,url:(props&&props.url)||location.href,active:true,windowId:1};if(typeof cb==='function')cb(t);return Promise.resolve(t);},
                    remove:function(id,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    reload:function(id,props,cb){try{if(B&&B.reloadActiveTab)B.reloadActiveTab(TOK);}catch(e){}if(typeof cb==='function')cb();return Promise.resolve();},
                    sendMessage:function(tid,msg,opts,cb){var c=typeof opts==='function'?opts:cb;return sendMsgImpl(msg,c);},
                    onUpdated:mkEvent(),
                    onActivated:mkEvent(),
                    onRemoved:mkEvent(),
                    onCreated:mkEvent()
                };
                var winObj={id:1,focused:true,top:0,left:0,width:window.innerWidth||412,height:window.innerHeight||915,incognito:false,type:'normal',state:'normal'};
                var windowsObj={
                    WINDOW_ID_NONE:-1,
                    WINDOW_ID_CURRENT:-2,
                    getCurrent:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c(winObj);return Promise.resolve(winObj);},
                    getLastFocused:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c(winObj);return Promise.resolve(winObj);},
                    getAll:function(opts,cb){var c=typeof opts==='function'?opts:cb;if(typeof c==='function')c([winObj]);return Promise.resolve([winObj]);},
                    create:function(d,cb){if(d&&d.url&&B&&B.openTab)B.openTab(TOK,d.url);if(typeof cb==='function')cb(winObj);return Promise.resolve(winObj);},
                    update:function(id,d,cb){if(typeof cb==='function')cb(winObj);return Promise.resolve(winObj);},
                    remove:function(id,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    onFocusChanged:mkEvent(),
                    onCreated:mkEvent(),
                    onRemoved:mkEvent()
                };
                var fontsList=[
                    {fontId:'Roboto',displayName:'Roboto'},
                    {fontId:'Noto Sans',displayName:'Noto Sans'},
                    {fontId:'Arial',displayName:'Arial'},
                    {fontId:'Georgia',displayName:'Georgia'},
                    {fontId:'Times New Roman',displayName:'Times New Roman'},
                    {fontId:'Courier New',displayName:'Courier New'},
                    {fontId:'Verdana',displayName:'Verdana'},
                    {fontId:'sans-serif',displayName:'Sans Serif'},
                    {fontId:'serif',displayName:'Serif'},
                    {fontId:'monospace',displayName:'Monospace'}
                ];
                var actionObj={
                    setIcon:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setBadgeText:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setBadgeBackgroundColor:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setTitle:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    setPopup:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},
                    getPopup:function(d,cb){if(typeof cb==='function')cb('');return Promise.resolve('');},
                    onClicked:mkEvent()
                };
                var chromeObj={
                    runtime:runtimeObj,
                    storage:{local:mkStorageArea('local'),sync:mkStorageArea('sync'),session:mkStorageArea('session'),managed:mkStorageArea('managed'),onChanged:onStorageChangedEv},
                    i18n:{getMessage:getI18nMsg,getUILanguage:function(){return 'en-US';},getAcceptLanguages:function(cb){var l=['en-US','en'];if(typeof cb==='function')cb(l);return Promise.resolve(l);}},
                    tabs:tabsObj,
                    windows:windowsObj,
                    fontSettings:{getFontList:function(cb){if(typeof cb==='function')cb(fontsList);return Promise.resolve(fontsList);}},
                    commands:{getAll:function(cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},onCommand:mkEvent()},
                    extension:{getURL:runtimeObj.getURL,getBackgroundPage:function(){return null;},getViews:function(){return [window];},inIncognitoContext:false,isAllowedIncognitoAccess:function(cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},isAllowedFileSchemeAccess:function(cb){if(typeof cb==='function')cb(false);return Promise.resolve(false);}},
                    management:{getSelf:function(cb){var s={id:EXT_ID,name:MANIFEST.name||EXT_ID,version:MANIFEST.version||'1.0',enabled:true,type:'extension',installType:'normal'};if(typeof cb==='function')cb(s);return Promise.resolve(s);}},
                    permissions:{contains:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},getAll:function(cb){var r={permissions:[],origins:['<all_urls>']};if(typeof cb==='function')cb(r);return Promise.resolve(r);},request:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},remove:function(p,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},onAdded:mkEvent(),onRemoved:mkEvent()},
                    action:actionObj,
                    browserAction:actionObj,
                    alarms:{create:function(){},clear:function(n,cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},clearAll:function(cb){if(typeof cb==='function')cb(true);return Promise.resolve(true);},get:function(n,cb){if(typeof cb==='function')cb(undefined);return Promise.resolve(undefined);},getAll:function(cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},onAlarm:mkEvent()},
                    contextMenus:{create:function(p,cb){if(typeof cb==='function')cb();return (p&&p.id)||'1';},update:function(i,p,cb){if(typeof cb==='function')cb();return Promise.resolve();},remove:function(i,cb){if(typeof cb==='function')cb();return Promise.resolve();},removeAll:function(cb){if(typeof cb==='function')cb();return Promise.resolve();},onClicked:mkEvent()},
                    webNavigation:{onCommitted:mkEvent(),onCompleted:mkEvent(),onBeforeNavigate:mkEvent(),onHistoryStateUpdated:mkEvent()},
                    scripting:{executeScript:function(d,cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);},insertCSS:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},removeCSS:function(d,cb){if(typeof cb==='function')cb();return Promise.resolve();},registerContentScripts:function(s,cb){if(typeof cb==='function')cb();return Promise.resolve();},unregisterContentScripts:function(f,cb){if(typeof cb==='function')cb();return Promise.resolve();},getRegisteredContentScripts:function(f,cb){if(typeof cb==='function')cb([]);return Promise.resolve([]);}}
                };
                window.chrome=chromeObj;
                window.browser=chromeObj;
            }catch(e){console.error('[ExtPageShimInit]',e);}
        })();"""
    }

    fun buildBlobDownloadJs(
        blobUrl: String,
        disposition: String,
        mime: String,
        currentPageUrl: String
    ): String {
        val qUrl = JSONObject.quote(blobUrl)
        val qDisp = JSONObject.quote(disposition)
        val qMime = JSONObject.quote(mime)
        val qPage = JSONObject.quote(currentPageUrl)
        val js = """(function(){
            try{
                var B=window.AurexBlobDl;if(!B)return;
                var sid='b_'+Date.now()+'_'+Math.floor(Math.random()*99999);
                var u=$qUrl,disp=$qDisp,hintMime=$qMime,pageUrl=$qPage;
                var suggested='';
                try{
                    if(window.__axBlobNames&&window.__axBlobNames[u])suggested=window.__axBlobNames[u];
                    if(!suggested){
                        var a=document.querySelector('a[href="'+u.replace(/"/g,'\\"')+'"][download]');
                        if(a&&(a.download||a.getAttribute('download')))suggested=a.download||a.getAttribute('download');
                    }
                }catch(e){}
                fetch(u).then(function(r){
                    if(!r.ok)throw new Error('Blob HTTP '+r.status);
                    return r.blob();
                }).then(function(blob){
                    var total=blob.size||0;
                    var effMime=(blob.type||hintMime||'application/octet-stream');
                    B.onStart(sid,u,suggested,disp,effMime,total,pageUrl,document.title||'');
                    var CHUNK=196608,off=0;
                    function next(){
                        if(off>=total){B.onEnd(sid);return;}
                        var slice=blob.slice(off,Math.min(total,off+CHUNK));
                        var fr=new FileReader();
                        fr.onload=function(){
                            try{
                                var s=String(fr.result||'');
                                var comma=s.indexOf(',');
                                var b64=comma>=0?s.slice(comma+1):s;
                                B.onChunk(sid,b64);
                                off+=slice.size;
                                setTimeout(next,0);
                            }catch(err){B.onError(sid,String(err));}
                        };
                        fr.onerror=function(){B.onError(sid,'Blob read failed');};
                        fr.readAsDataURL(slice);
                    }
                    next();
                }).catch(function(err){B.onError(sid,String(err));});
            }catch(e){}
        })();"""
        return js
    }
}
