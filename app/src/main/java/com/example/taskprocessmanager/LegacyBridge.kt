package com.example.taskprocessmanager

/**
 * Legacy Bridge: nama jembatan TPM yang lama tetap berjalan walau namanya diganti.
 * Aturan: nama lama tidak dihapus; tambahkan satu baris di ALIASES (lama -> baru). Pemakaian nama lama dicatat di Events.
 * API_LEVEL naik setiap ada tambahan atau perubahan jembatan; halaman bisa membacanya lewat TPM.api().
 */
object LegacyBridge {
    const val API_LEVEL = 2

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
        sb.append("})();")
        return sb.toString()
    }
}
