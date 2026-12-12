package com.osman.floatingbrowser

import android.graphics.Rect
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView

/** Debug-only, isolated fixture: no requests or data from a real account. */
internal object MonitorFixture{
    const val URL="https://chatgpt.com/c/floating-browser-ci-fixture"
    data class Window(val web:WebView,val minimize:()->Unit,val bounds:()->Rect)
    @Volatile var window:Window?=null
    fun attach(web:WebView,minimize:()->Unit,bounds:()->Rect){window=Window(web,minimize,bounds)}
    fun response(r:WebResourceRequest):WebResourceResponse?{
        if(!r.isForMainFrame||r.url.toString()!=URL)return null
        val html="""
<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><title>Mini CI fixture</title>
<main id="thread"><article data-testid="conversation-turn-1"><div data-message-author-role="assistant" data-message-id="a0"><div class="markdown">Existing answer</div></div></article></main>
<form data-chatgpt-composer><textarea id="prompt-textarea"></textarea><button id="composer-submit-button" data-testid="send-button" aria-label="Send prompt" type="button">Send</button></form>
<script>
const thread=document.querySelector('#thread'), button=document.querySelector('#composer-submit-button');
let n=1;
window.fixtureStart=()=>{
  document.querySelector('form').dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));
  thread.insertAdjacentHTML('beforeend','<article data-testid="conversation-turn-'+(++n)+'"><div data-message-author-role="user" data-message-id="u'+n+'">CI prompt</div></article>');
  button.dataset.testid='stop-button';button.setAttribute('aria-label','Stop generating');button.textContent='Stop';
  return true;
};
window.fixtureFinish=()=>{
  button.dataset.testid='send-button';button.setAttribute('aria-label','Send prompt');button.textContent='Send';
  thread.insertAdjacentHTML('beforeend','<article data-testid="conversation-turn-'+(++n)+'"><div data-message-author-role="assistant" data-message-id="a'+n+'"><div class="markdown">CI generated response '+n+'</div></div><button data-testid="copy-turn-action-button">Copy</button></article>');
  return true;
};
</script>
""".trimIndent()
        return WebResourceResponse("text/html","UTF-8",html.byteInputStream())
    }
}
