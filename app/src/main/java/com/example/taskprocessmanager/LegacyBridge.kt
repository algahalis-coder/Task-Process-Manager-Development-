package com.example.taskprocessmanager

/**
 * Legacy Bridge: nama jembatan TPM yang lama tetap berjalan walau namanya diganti.
 * Aturan: nama lama tidak dihapus; tambahkan satu baris di ALIASES (lama -> baru). Pemakaian nama lama dicatat di Events.
 * API_LEVEL naik setiap ada tambahan atau perubahan jembatan; halaman bisa membacanya lewat TPM.api().
 */
object LegacyBridge {
    const val API_LEVEL = 7

    /** nama lama -> nama baru */
    val ALIASES: Map<String, String> = mapOf(
        // nama awal yang sempat diusulkan sebelum dirapikan
        "Notifyinfo" to "NotifyInfo",
        "NotifyServiceSlient" to "NotifyServiceSilent",
    )

    /** Skrip yang memasang alias dan pembungkus dialog. Aman dijalankan berulang. */
    fun script(): String {
        val sb = StringBuilder()
        sb.append("(function(){var T=window.TPM;if(!T||T.__compat)return;try{T.__compat=1}catch(e){}")
        // alias nama lama
        sb.append("var A={")
        sb.append(ALIASES.entries.joinToString(",") { "'${it.key}':'${it.value}'" })
        sb.append("};")
        sb.append("Object.keys(A).forEach(function(o){if(T[o])return;var n=A[o];T[o]=function(){try{if(T.LegacyUsed)T.LegacyUsed(o,n)}catch(e){}return T[n].apply(T,arguments)}});")
        // dialog: objek -> JSON, hasil lewat Promise
        sb.append("var P=window.__tpmDlgP||(window.__tpmDlgP={}),c=0;window.__tpmDlgDone=function(i,r){var f=P[i];if(f){delete P[i];f(r)}};")
        sb.append("T.DialogContent=function(o){try{return T.DialogContentRaw(typeof o==='string'?o:JSON.stringify(o||{}))}catch(e){return false}};")
        sb.append("T.RunDialogs=function(){return new Promise(function(res){var id=Date.now().toString(36)+(++c);P[id]=res;var r;try{r=JSON.parse(T.DialogRunRaw(id))}catch(e){r={ditolak:'galat'}}if(!r.ok){delete P[id];res(r)}})};")
        // baca info sistem: dua langkah (SendRequestRead -> ReceiveRead) dan jalan pintas satu jenis
        sb.append("var RP={},rc=0;window.__tpmReadDone=function(i,d){var f=RP[i];if(f){delete RP[i];f(d)}};")
        sb.append("T.SendRequestRead=function(l){try{return JSON.parse(T.ReadRequestRaw(JSON.stringify(l||[])))}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.ReceiveRead=function(){return new Promise(function(res){var id=Date.now().toString(36)+(++rc);var r;try{r=JSON.parse(T.ReadReceiveRaw(id))}catch(e){r={ditolak:'galat'}}if(r.ok&&r.data)res(r.data);else if(r.ok&&r.menunggu)RP[id]=res;else res(r)})};")
        sb.append("['Memory','CPU','Network'].forEach(function(k){var key=k.toLowerCase();T['Read'+k]=function(){var r;try{r=JSON.parse(T.ReadRequestRaw(JSON.stringify([key])))}catch(e){return Promise.resolve({ditolak:'galat'})}if(!r.ok)return Promise.resolve(r);return T.ReceiveRead().then(function(d){return d&&d[key]!==undefined?d[key]:d})}});")
        sb.append("T.ReadLogShow=function(t,f,l){try{return Promise.resolve(JSON.parse(T.ReadLogShowRaw(String(t||''),String(f||'semua'),(l|0)||200)))}catch(e){return Promise.resolve({ditolak:'galat'})}};")
        // Mode Game dan UI di atas halaman
        sb.append("T.StartGameMode=function(o){try{return JSON.parse(T.StartGameModeRaw(JSON.stringify(o||{})))}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.EndGameMode=function(){try{return JSON.parse(T.EndGameModeRaw())}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.CreateUI=function(l){try{return JSON.parse(T.CreateUIRaw(JSON.stringify(l||[])))}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.UpdateUI=function(i,o){try{return JSON.parse(T.UpdateUIRaw(String(i),JSON.stringify(o||{})))}catch(e){return {ditolak:'galat'}}};")
        // Perpustakaan bersama
        sb.append("['ListLibrary','LibraryObject','LoadLibraryObject','LoadModelObject','LibraryScriptModel'].forEach(function(n){T[n]=function(a){try{return JSON.parse(T[n+'Raw'](String(a||'')))}catch(e){return {ditolak:'galat'}}}});")
        sb.append("var LP={},lc=0;window.__tpmLibDone=function(i,r){var f=LP[i];if(f){delete LP[i];f(r)}};")
        sb.append("T.RequestLibraryObject=function(n){return new Promise(function(res){var id=Date.now().toString(36)+(++lc);LP[id]=res;var r;try{r=JSON.parse(T.RequestLibraryObjectRaw(String(n||''),id))}catch(e){r={ditolak:'galat'}}if(!r.ok){delete LP[id];res(r)}else if(r.selesai){delete LP[id];try{res(JSON.parse(T.LoadLibraryObjectRaw(String(n))))}catch(e){res({ditolak:'galat'})}}})};")
        // Mabar offline
        sb.append("T.HostRoomStatus=function(v){try{var r=JSON.parse(T.HostRoomStatusRaw(v===undefined?-1:(v|0)));return v===undefined&&r.status!==undefined?r.status:r}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.StartOfflineWireless=function(o){try{return Promise.resolve(JSON.parse(T.StartOfflineWirelessRaw(JSON.stringify(o||{}))))}catch(e){return Promise.resolve({ditolak:'galat'})}};")
        sb.append("T.ListOfflineWireless=function(){try{return JSON.parse(T.ListOfflineWirelessRaw())}catch(e){return []}};")
        sb.append("var NP={},nc=0;window.__tpmNetDone=function(i,r){var f=NP[i];if(f){delete NP[i];f(r)}};")
        sb.append("T.ConnectSocket=function(o){return new Promise(function(res){var id=Date.now().toString(36)+(++nc);NP[id]=res;var r;try{r=JSON.parse(T.ConnectSocketRaw(JSON.stringify(o||{}),id))}catch(e){r={ditolak:'galat'}}if(!r.ok||r.selesai){delete NP[id];res(r)}})};")
        sb.append("T.SendSocket=function(d,k){try{return JSON.parse(T.SendSocketRaw(JSON.stringify(d===undefined?null:d),k?String(k):''))}catch(e){return {ditolak:'galat'}}};")
        sb.append("T.EndOfflineWireless=function(){try{return JSON.parse(T.EndOfflineWirelessRaw())}catch(e){return {ditolak:'galat'}}};")
        // Chat, Server Virtual, ServerInfo
        sb.append("function J(f){try{return JSON.parse(f())}catch(e){return {ditolak:'galat'}}}function S(v){return JSON.stringify(v===undefined?null:v)}")
        sb.append("T.SendChat=function(t,k){return J(function(){return T.SendChatRaw(String(t==null?'':t),k?String(k):'')})};")
        sb.append("T.ChatHistory=function(){var r=J(function(){return T.ChatHistoryRaw()});return r.riwayat||[]};")
        sb.append("T.MuteChat=function(i,b){return J(function(){return T.MuteChatRaw(String(i),!!b)})};")
        sb.append("T.ServerSave=function(k,v){return J(function(){return T.ServerSaveRaw(String(k),S(v))})};")
        sb.append("T.ServerLoad=function(k){var r=J(function(){return T.ServerLoadRaw(String(k))});return r.ada?r.nilai:undefined};")
        sb.append("T.ServerDelete=function(k){return J(function(){return T.ServerDeleteRaw(String(k))})};")
        sb.append("T.ServerKeys=function(){var r=J(function(){return T.ServerKeysRaw()});return r.kunci||[]};")
        sb.append("T.ClientSave=function(k,v){return J(function(){return T.ClientSaveRaw(String(k),S(v))})};")
        sb.append("T.ClientLoad=function(k){var r=J(function(){return T.ClientLoadRaw(String(k))});return r.ada?r.nilai:undefined};")
        sb.append("function B(x){if(typeof x==='string')return x;var u=x instanceof ArrayBuffer?new Uint8Array(x):x,s='',i=0;for(;i<u.length;i+=8192)s+=String.fromCharCode.apply(null,u.subarray(i,i+8192));return btoa(s)}")
        sb.append("T.ServerAssetAdd=function(n,d){return J(function(){return T.ServerAssetAddRaw(String(n),B(d))})};")
        sb.append("T.ServerFileAdd=function(n,d){return J(function(){return T.ServerFileAddRaw(String(n),B(d))})};")
        sb.append("T.ServerAssetList=function(){var r=J(function(){return T.ServerAssetListRaw()});return r.daftar||[]};")
        sb.append("T.ServerFileList=function(){var r=J(function(){return T.ServerFileListRaw()});return r.daftar||[]};")
        sb.append("T.ServerInfo=function(){return J(function(){return T.ServerInfoRaw()})};")
        sb.append("T.KickPlayer=function(i){return J(function(){return T.KickPlayerRaw(String(i))})};")
        sb.append("T.ServerForget=function(i){return J(function(){return T.ServerForgetRaw(String(i))})};")
        // Bagikan, Salin, Getar, Lokasi, Kamera
        sb.append("T.Share=function(o){if(typeof o==='string')o={teks:o};return J(function(){return T.ShareRaw(JSON.stringify(o||{}))})};")
        sb.append("T.Copy=function(t){return J(function(){return T.CopyRaw(String(t==null?'':t))})};")
        sb.append("T.Vibrate=function(p){return J(function(){return T.VibrateRaw(JSON.stringify(p===undefined?200:p))})};")
        sb.append("var LC={},lq=0;window.__tpmLocDone=function(i,r){var f=LC[i];if(f){delete LC[i];f(r)}};")
        sb.append("T.ReadLocation=function(){return new Promise(function(res){var id=Date.now().toString(36)+(++lq);LC[id]=res;var r=J(function(){return T.ReadLocationRaw(id)});if(!r.ok){delete LC[id];res(r)}})};")
        sb.append("var CM={},cq=0;window.__tpmCamDone=function(i,r){var f=CM[i];if(f){delete CM[i];f(r)}};")
        sb.append("T.TakePhoto=function(){return new Promise(function(res){var id=Date.now().toString(36)+(++cq);CM[id]=res;var r=J(function(){return T.TakePhotoRaw(id)});if(!r.ok){delete CM[id];res(r)}})};")
        sb.append("})();")
        return sb.toString()
    }
}
