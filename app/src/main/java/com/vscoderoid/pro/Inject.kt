package com.vscoderoid.pro

import org.json.JSONObject

/** CSS injected into the VS Code workbench page (the one IDE page; no second UI is created). */
object Inject {
    private const val CSS = """
.monaco-workbench .part.statusbar{overflow-x:auto!important;overflow-y:hidden!important;scrollbar-width:none;touch-action:pan-x;-webkit-overflow-scrolling:touch}
.monaco-workbench .part.statusbar::-webkit-scrollbar{display:none;width:0;height:0}
.monaco-workbench .part.statusbar,.monaco-workbench .part.statusbar *{touch-action:pan-x!important}
.monaco-workbench .part.statusbar .items-container{flex-wrap:nowrap!important;flex:0 0 auto!important;width:auto!important}
.monaco-workbench .part.statusbar .right-items{margin-left:auto!important}
.monaco-workbench .part.statusbar .statusbar-item{flex:0 0 auto!important;white-space:nowrap!important;max-width:none!important}
.monaco-workbench .part.statusbar .statusbar-item>a,.monaco-workbench .part.statusbar .statusbar-item .statusbar-item-label{overflow:visible!important;text-overflow:clip!important;max-width:none!important}
"""


    /**
     * VS Code's own touch "Gesture" handler preventDefault()s touches and kills native scrolling, so the status bar never moved.
     * Touches that start in the status bar are kept away from it (capture phase on window): the browser pans/flings natively
     * and taps still produce normal clicks. (Reproduced and verified with touch events in headless Chromium on a mock page.)
     */
    private const val SWIPE_JS = "(function(){if(window.__vscSbSwipe)return;window.__vscSbSwipe=true;" +
        "function inBar(e){var t=e.target;return !!(t&&t.closest&&t.closest('.part.statusbar'));}" +
        "['touchstart','touchmove','touchend','touchcancel'].forEach(function(n){" +
        "window.addEventListener(n,function(e){if(inBar(e))e.stopImmediatePropagation();},{capture:true,passive:true});});})();"


    /**
     * Terminal: VS Code's touch Gesture handler preventDefault()s the touch and focuses the hidden terminal textarea on touchend, so a
     * vertical swipe neither scrolls nor stays keyboard-free (same cause as the status bar). Touches that start in the terminal are kept
     * away from that handler (capture phase); a vertical drag becomes wheel events and never focuses the terminal; a real tap focuses the
     * terminal itself, so the keyboard opens only on an intentional tap. (Verified on a mock page in headless Chromium; the real VS Code
     * terminal on the phone has to confirm it.)
     */
    /** Long-press on terminal output starts a text selection with two drag handles (uses xterm's own selection, no extra cursor). */
    /** Captures xterm.js Terminal objects (they are registered in a Set by VS Code) so selection can use the terminal's real buffer. Must run before the terminal is created: also called from onPageStarted. */
    const val TERM_HOOK_JS = """(function(){if(Set.prototype.__vscHook)return;var terms=window.__vscTerms=window.__vscTerms||[],add=Set.prototype.add;
Set.prototype.add=function(o){try{if(o&&typeof o==='object'&&typeof o.getSelectionPosition==='function'&&typeof o.select==='function'&&terms.indexOf(o)<0)terms.push(o)}catch(e){}return add.call(this,o)};
Set.prototype.__vscHook=true;})();"""

    private const val SELECT_JS = """(function(){if(window.__vscSel)return;
var cur=null,h=[null,null],tick=0;
function termOf(el){var T=window.__vscTerms||[],x=el&&el.closest&&el.closest('.xterm');if(!x)return null;for(var i=0;i<T.length;i++){if(T[i].element===x)return T[i]}return null}
function geom(t){var s=t.element.querySelector('.xterm-screen');if(!s)return null;var r=s.getBoundingClientRect();if(r.width<10||r.height<10)return null;
  return {left:r.left,top:r.top,right:r.right,bottom:r.bottom,cols:t.cols,rows:t.rows,cw:r.width/t.cols,ch:r.height/t.rows,vy:t.buffer.active.viewportY}}
function lin(p,cols){return p.r*cols+p.c}
/* The selection is the range between the two handle points P0 and P1 (boundaries: c = 0..cols, r = absolute buffer row, end exclusive).
   Whatever handle moves, the text between the two points is selected - so the direction always follows the finger. */
function apply(){var t=cur.term,cols=t.cols,a=cur.p[0],b=cur.p[1],lo=lin(a,cols)<=lin(b,cols)?a:b,hi=lo===a?b:a,len=lin(hi,cols)-lin(lo,cols);
  if(len<1){len=1;} t.select(lo.c>=cols?0:lo.c,lo.c>=cols?lo.r+1:lo.r,len);}
function mk(i){var d=document.createElement('div');d.style.cssText='position:fixed;z-index:2147483647;width:44px;height:44px;touch-action:none;display:none';
  d.innerHTML='<div style="position:absolute;left:11px;top:6px;width:22px;height:22px;background:#2f81f7;border:2px solid #fff;border-radius:'+(i?'0 50% 50% 50%':'50% 0 50% 50%')+';box-shadow:0 1px 4px rgba(0,0,0,.5)"></div>';
  d.addEventListener('touchstart',function(e){e.stopPropagation();e.preventDefault();drag(i,e)},{passive:false});document.body.appendChild(d);return d;}
function hideAll(){clearInterval(tick);h.forEach(function(d){if(d)d.style.display='none'})}
function place(){if(!cur)return;var t=cur.term;if(!t.hasSelection()){hideAll();cur=null;return}var g=geom(t);if(!g)return;
  cur.p.forEach(function(p,i){var vr=p.r-g.vy,y=g.top+(vr+1)*g.ch,x=g.left+p.c*g.cw,vis=vr>=0&&vr<g.rows;var d=h[i];d.style.display=vis?'block':'none';d.style.left=(x-22)+'px';d.style.top=(y-6)+'px'})}
function show(){if(!h[0]){h[0]=mk(0);h[1]=mk(1)}place();clearInterval(tick);tick=setInterval(place,80)}
function copy(){if(!cur)return;var s=cur.term.getSelection();if(s&&window.VSCBridge&&VSCBridge.copyText)VSCBridge.copyText(s)}
function drag(i,e0){if(!cur)return;var g0=geom(cur.term);if(!g0)return;var t0=e0.touches[0],id=t0.identifier,p0=cur.p[i];
  var ax=g0.left+p0.c*g0.cw,ay=g0.top+(p0.r-g0.vy+1)*g0.ch,ox=t0.clientX-ax,oy=t0.clientY-ay,fx=t0.clientX,fy=t0.clientY,auto=0;
  function target(){var g=geom(cur.term);if(!g)return;var x=fx-ox,y=fy-oy;
    var c=Math.max(0,Math.min(g.cols,Math.round((x-g.left)/g.cw))),vr=Math.max(0,Math.min(g.rows-1,Math.round((y-g.top)/g.ch)-1));
    cur.p[i]={c:c,r:vr+g.vy};apply();place();auto=y<g.top+g.ch*0.6?-1:(y>g.bottom-g.ch*0.4?1:0)}
  var iv=setInterval(function(){if(!auto||!cur)return;cur.term.scrollLines(auto);target()},60);
  function mv(e){var t=[].slice.call(e.touches).filter(function(x){return x.identifier===id})[0];if(!t)return;e.preventDefault();fx=t.clientX;fy=t.clientY;target()}
  function up(){document.removeEventListener('touchmove',mv,true);document.removeEventListener('touchend',up,true);document.removeEventListener('touchcancel',up,true);clearInterval(iv);copy()}
  document.addEventListener('touchmove',mv,{capture:true,passive:false});document.addEventListener('touchend',up,true);document.addEventListener('touchcancel',up,true);}
var SEP=/[\s()\[\]{}<>,;"'`|]/;
window.__vscSel={
  active:function(){return !!cur},
  press:function(x,y,el){var t=termOf(el);if(!t)return false;var g=geom(t);if(!g)return false;
    var c=Math.max(0,Math.min(g.cols-1,Math.floor((x-g.left)/g.cw))),r=Math.max(0,Math.min(g.rows-1,Math.floor((y-g.top)/g.ch)))+g.vy;
    var line=t.buffer.active.getLine(r),txt=line?line.translateToString(false):'',s=c,e=c+1;
    if(txt&&c<txt.length&&!SEP.test(txt.charAt(c))){while(s>0&&!SEP.test(txt.charAt(s-1)))s--;while(e<txt.length&&!SEP.test(txt.charAt(e)))e++}
    cur={term:t,p:[{c:s,r:r},{c:e,r:r}]};apply();show();copy();return true},
  clear:function(){if(!cur)return;try{cur.term.clearSelection()}catch(e){}hideAll();cur=null}
};
})();"""

    private const val TERM_TOUCH_JS = """(function(){if(window.__vscTermTouch)return;window.__vscTermTouch=true;var st=null,lastScroll=0,fling=0,pts=[],DIR=1;
function inTerm(e){var t=e.target;return !!(t&&t.closest&&t.closest('.terminal-wrapper,.xterm'));}
window.addEventListener('touchstart',function(e){fling=0;if(!inTerm(e)||e.touches.length!==1){st=null;return;}e.stopImmediatePropagation();var t=e.touches[0];pts=[];st={y:t.clientY,x:t.clientX,sy:t.clientY,moved:false,el:e.target,t0:Date.now(),menu:false};var s1=st;s1.lp=setTimeout(function(){if(st===s1&&!s1.moved&&window.__vscSel&&__vscSel.press(s1.x,s1.y,s1.el)){s1.menu=true;s1.sel=true;}},450);},{capture:true,passive:true});
window.addEventListener('touchmove',function(e){if(!st)return;e.stopImmediatePropagation();var t=e.touches[0],dy=t.clientY-st.y;st.y=t.clientY;
if(!st.moved&&Math.abs(t.clientY-st.sy)<8&&Math.abs(t.clientX-st.x)<8)return;if(st.sel){if(e.cancelable)e.preventDefault();return;}clearTimeout(st.lp);if(!st.moved){var a=document.activeElement;if(a&&a.classList&&a.classList.contains('xterm-helper-textarea'))a.blur();}st.moved=true;lastScroll=Date.now();if(e.cancelable)e.preventDefault();
var tg=document.elementFromPoint(t.clientX,t.clientY)||st.el;pts.push({t:Date.now(),y:t.clientY});if(pts.length>6)pts.shift();st.x=t.clientX;st.lx=t.clientX;st.ly=t.clientY;tg.dispatchEvent(new WheelEvent('wheel',{deltaY:DIR*dy,deltaMode:0,clientX:t.clientX,clientY:t.clientY,bubbles:true,cancelable:true}));},{capture:true,passive:false});
window.addEventListener('touchend',function(e){if(!st)return;e.stopImmediatePropagation();var s0=st;st=null;clearTimeout(s0.lp);if(s0.sel){if(e.cancelable)e.preventDefault();return;}if(s0.moved){if(e.cancelable)e.preventDefault();lastScroll=Date.now();momentum(s0);return;}
if(s0.menu||Date.now()-s0.t0>400){if(e.cancelable)e.preventDefault();return;}
if(window.__vscSel&&__vscSel.active())__vscSel.clear();
var w=s0.el.closest&&s0.el.closest('.terminal-wrapper'),ta=w&&w.querySelector('.xterm-helper-textarea');if(ta)setTimeout(function(){if(document.activeElement!==ta)ta.focus();},0);},{capture:true,passive:false});
window.addEventListener('touchcancel',function(){if(st)clearTimeout(st.lp);st=null;},{capture:true,passive:true});
function momentum(s0){var n=pts.length;if(n<2)return;var a=pts[0],b=pts[n-1],dt=b.t-a.t;if(dt<=0||Date.now()-b.t>80)return;var v=(b.y-a.y)/dt*16;if(Math.abs(v)<4)return;
var id=++fling,x=s0.lx,y=s0.ly;function step(){if(fling!==id)return;var tg=document.elementFromPoint(x,y);if(!tg||!(tg.closest&&tg.closest('.terminal-wrapper,.xterm')))return;
tg.dispatchEvent(new WheelEvent('wheel',{deltaY:DIR*v,deltaMode:0,clientX:x,clientY:y,bubbles:true,cancelable:true}));lastScroll=Date.now();v*=0.95;if(Math.abs(v)>0.6)requestAnimationFrame(step);}
requestAnimationFrame(step);}
window.addEventListener('contextmenu',function(){if(st)st.menu=true;},true);
window.addEventListener('pointerdown',function(e){if(e.pointerType==='touch'&&inTerm(e))e.stopImmediatePropagation();},true);
document.addEventListener('focusin',function(e){if(!window.__vscAllowFocus&&Date.now()-Math.max(lastScroll,window.__vscNoFocus||0)<500&&e.target&&e.target.classList&&e.target.classList.contains('xterm-helper-textarea'))e.target.blur();},true);
})();"""

    /**
     * While the editor or terminal is being typed in, menus must not take the focus: the soft keyboard would close, the page would
     * resize and VS Code closes menus on a resize. The keyboard stays up and the menu opens above it.
     * Without focus a menu no longer closes by itself on an outside touch, so an outside touch sends the mousedown that closes it.
     */
    private const val MENU_JS = """(function(){if(window.__vscMenu)return;window.__vscMenu=true;
function typing(){var a=document.activeElement;return !!(a&&a.classList&&(a.classList.contains('inputarea')||a.classList.contains('xterm-helper-textarea')));}
var focus=HTMLElement.prototype.focus;
HTMLElement.prototype.focus=function(o){if(typing()&&this.closest&&this.closest('.monaco-menu,.menubar,.menubar-menu-button,.monaco-action-bar'))return;return focus.call(this,o);};
function inside(e,s){return e.composedPath().some(function(n){return n.matches&&n.matches(s);});}
window.addEventListener('mousedown',function(e){if(typing()&&inside(e,'.monaco-menu,.menubar-menu-button,.monaco-action-bar .action-item'))e.preventDefault();},true);
function open(){var roots=[document];document.querySelectorAll('.shadow-root-host').forEach(function(h){if(h.shadowRoot)roots.push(h.shadowRoot);});
return roots.some(function(r){return Array.prototype.some.call(r.querySelectorAll('.monaco-menu'),function(m){return m.getBoundingClientRect().height>0;});});}
window.addEventListener('pointerdown',function(e){if(e.pointerType==='touch'&&typing()&&!inside(e,'.monaco-menu,.menubar')&&open())
document.body.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));},true);
})();"""

    /** The green Start button in Run and Debug: bigger touch area, and if a tap on it produces no click, the same click is made (identical to the F5 path). */
    /**
     * The green start button of the Debug toolbar and the "Run and Debug" button of the empty Debug view do the same as F5: the key is
     * pressed for real (VSCBridge.f5), so the app's F5 command (language of the open file -> right debugger) is the ONE place that decides.
     * A short touch on the small button is also accepted (pointerup without a click).
     */
    private const val DEBUG_PLAY_JS = """(function(){if(window.__vscPlay)return;window.__vscPlay=true;
var st=document.createElement('style');st.textContent='.start-debug-action-item .codicon-debug-start{min-width:36px!important;min-height:28px!important;display:inline-flex!important;align-items:center;justify-content:center}';document.head.appendChild(st);
var gotClick=0,timer=0,last=0;
function box(e){var t=e.target;return t&&t.closest?t.closest('.start-debug-action-item'):null}
function skip(e){return !!(e.target.closest&&e.target.closest('.configuration,select,.monaco-select-box'))}
function runBtn(e){var b=e.target&&e.target.closest?e.target.closest('.monaco-button'):null;if(!b||!b.closest('.debug-viewlet,.welcome-view'))return null;var t=(b.textContent||'').trim();return /^Run and Debug$/i.test(t)?b:null}
function go(){var n=Date.now();if(n-last<700)return;last=n;if(window.VSCBridge&&VSCBridge.f5)VSCBridge.f5();}
window.addEventListener('click',function(e){var c=box(e);if(c&&!skip(e)){gotClick=Date.now();e.stopImmediatePropagation();e.preventDefault();go();return;}
  if(runBtn(e)){e.stopImmediatePropagation();e.preventDefault();go();}},true);
window.addEventListener('pointerup',function(e){var c=box(e);if(!c||skip(e)||!e.isTrusted)return;var t0=Date.now();clearTimeout(timer);
  timer=setTimeout(function(){if(gotClick>=t0)return;go();},400);},true);
})();"""

    /** The Toolchain button in the Activity Bar opens the full-screen Toolchain (native overlay) instead of a VS Code editor tab. */
    private const val TOOLCHAIN_JS = """(function(){if(window.__vscTc)return;window.__vscTc=true;
function hit(e){var t=e.target&&e.target.closest&&e.target.closest('.activitybar .action-item');if(!t)return false;
var l=(t.getAttribute('aria-label')||'')+' '+((t.querySelector('a.action-label')||{}).title||'');return /(^|\s)Toolchain(\s|$)/.test(l)&&window.VSCBridge;}
['pointerdown','mousedown','mouseup','pointerup','touchstart','touchend'].forEach(function(n){window.addEventListener(n,function(e){if(hit(e))e.stopImmediatePropagation();},true);});
window.addEventListener('click',function(e){if(hit(e)){e.stopImmediatePropagation();e.preventDefault();VSCBridge.openToolchain();}},true);
})();"""

    /**
     * "Open Folder" (File menu, Explorer button, Welcome page, Command Palette, shortcut) all end in the same VS Code box titled
     * "Open Folder", which would browse the whole Debian system. When that box appears it is hidden at once and the app shows its own
     * choice (on the device / in the app's storage) instead. Other boxes (Open File, Add Folder, palette...) are not touched.
     */
    private const val OPEN_FOLDER_JS = """(function(){if(window.__vscOpenFolder)return;window.__vscOpenFolder=true;
function title(w){var t=w.querySelector('.quick-input-title');return t?(t.textContent||'').trim():''}
function shown(w){return w.style.display!=='none'&&w.offsetHeight>0}
var armed=true,obs=null;
function check(w){if(!shown(w)){w.style.visibility='';armed=true;return}
  if(armed&&title(w)==='Open Folder'&&window.VSCBridge&&VSCBridge.openFolder){armed=false;w.style.visibility='hidden';VSCBridge.openFolder();}}
function attach(){var w=document.querySelector('.quick-input-widget');if(!w)return false;
  obs=new MutationObserver(function(){check(w)});obs.observe(w,{attributes:true,attributeFilter:['style','class'],childList:true,subtree:true,characterData:true});check(w);return true}
if(!attach()){var iv=setInterval(function(){if(attach())clearInterval(iv)},400)}
})();"""

    /** Returns the theme's editor background and paints the page with it, so no white shows while the keyboard slides. */
    const val COLOR_JS = "(function(){var w=document.querySelector('.monaco-workbench');if(!w)return '';" +
        "var c=getComputedStyle(w).getPropertyValue('--vscode-editor-background').trim();if(c.length!==7)return '';" +
        "document.documentElement.style.background=c;document.body.style.background=c;return c;})()"

    /** Status bar becomes swipeable left/right so every item is reachable without making it taller. */
    val JS: String = "(function(){if(document.getElementById('vsc-mobile-css'))return;" +
        "var s=document.createElement('style');s.id='vsc-mobile-css';s.textContent=" + JSONObject.quote(":root{--sbh:${Config.STATUSBAR_PX}px}" + CSS + Logo.CSS) +
        ";document.head.appendChild(s);})();" + SWIPE_JS + MENU_JS + TERM_HOOK_JS + SELECT_JS + TERM_TOUCH_JS + TOOLCHAIN_JS + DEBUG_PLAY_JS + OPEN_FOLDER_JS
}
