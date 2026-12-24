package com.appgrowstack.campaign

import kotlinx.serialization.json.JsonObject

public object RemoteScreenPage {
    public const val ORIGIN: String = "https://appassets.androidplatform.net"
    public const val PREFIX: String = "/ags-screen/"
    public const val BRIDGE_OBJECT: String = "agsScreenHost"

    public fun url(sha256: String): String = "$ORIGIN$PREFIX$sha256/index.html"

    public fun shaOf(url: String): String? {
        if (!url.startsWith(ORIGIN + PREFIX)) return null
        val rest = url.removePrefix(ORIGIN + PREFIX)
        val sha = rest.substringBefore('/')
        return if (rest == "$sha/index.html" && Regex("^[0-9a-f]{64}$").matches(sha)) sha else null
    }

    public data class Insets(val top: Int = 0, val right: Int = 0, val bottom: Int = 0, val left: Int = 0)

    public const val HOLD_ID: String = "ags-hold"

    public const val HOLD_STYLE: String = "<style id=\"$HOLD_ID\">*,*::before,*::after{animation-play-state:paused!important}</style>"

    public const val RESUME_SCRIPT: String = "(function(){var s=document.getElementById('$HOLD_ID');if(s){s.remove();}})();"

    public const val PAUSE_SCRIPT: String = "(function(){if(document.getElementById('$HOLD_ID')){return;}var s=document.createElement('style');" +
        "s.id='$HOLD_ID';s.textContent='*,*::before,*::after{animation-play-state:paused!important}';" +
        "var put=function(){var r=document.documentElement;if(!r){return false;}r.appendChild(s);return true;};" +
        "if(!put()){new MutationObserver(function(x,o){if(put()){o.disconnect();}}).observe(document,{childList:true});}})();"

    public fun contextScript(context: JsonObject): String =
        "Object.defineProperty(window,'agsScreenContext',{value:Object.freeze($context),writable:false,configurable:false});"

    public fun held(page: String): String = intoHead(page, HOLD_STYLE)

    public fun page(html: String, insets: Insets): String {
        val style = "<style>:root{--ags-safe-area-inset-top:${insets.top}px;--ags-safe-area-inset-right:${insets.right}px;" +
            "--ags-safe-area-inset-bottom:${insets.bottom}px;--ags-safe-area-inset-left:${insets.left}px;color-scheme:light dark}" +
            "html{font-family:Roboto,system-ui,sans-serif;-webkit-text-size-adjust:100%;overscroll-behavior:none}" +
            "*{-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;-webkit-tap-highlight-color:transparent}</style>"
        return intoHead(html, style)
    }

    private fun intoHead(html: String, style: String): String {
        val head = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        return if (head != null) html.substring(0, head.range.last + 1) + style + html.substring(head.range.last + 1) else style + html
    }

    public const val DOCUMENT_START_SCRIPT: String =
        "(function(){try{Object.defineProperty(document,'cookie',{get:function(){return ''},set:function(){}});}catch(e){}" +
            "try{Object.defineProperty(window,'indexedDB',{value:undefined});}catch(e){}" +
            "window.alert=function(){};window.confirm=function(){return false};window.prompt=function(){return null};window.open=function(){return null};})();"
}
