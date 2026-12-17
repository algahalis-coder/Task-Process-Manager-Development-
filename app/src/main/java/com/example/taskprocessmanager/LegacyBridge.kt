package com.example.taskprocessmanager

/**
 * Legacy Bridge: nama jembatan TPM yang lama tetap berjalan walau namanya diganti.
 * Aturan: nama lama tidak dihapus; tambahkan satu baris di ALIASES (lama -> baru). Pemakaian nama lama dicatat di Events.
 * API_LEVEL naik setiap ada tambahan atau perubahan jembatan; halaman bisa membacanya lewat TPM.api().
 */
object LegacyBridge {
    const val API_LEVEL = 6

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
        sb.append("})();")
        return sb.toString()
    }
}
