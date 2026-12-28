package.path = "docucraft.koplugin/?.lua;" .. package.path
local shown,closed = {},0
local manager = {
    setDirty=function() end,
    show=function(_,w) shown[#shown+1]=w end,
    close=function() closed=closed+1 end,
    nextTick=function(_,fn) fn() end,
}
local widget = {new=function(_,o)
    o.reinit=function(self) if self.init then self:init() end end
    o:reinit()
    return o
end}
package.loaded["ui/uimanager"]=manager
package.loaded["ui/widget/container/widgetcontainer"]={extend=function(_,t) return t end}
for _,name in ipairs{"buttondialog","spinwidget","infomessage","horizontalgroup","horizontalspan","imagewidget","textboxwidget"} do
    package.loaded["ui/widget/"..name]=widget
end
widget.init=function(self)
    assert(self._added_widgets[1][1].file=="docucraft.koplugin/ic_conversion.png")
end
package.loaded.dispatcher={registerAction=function() end}
package.loaded.device={screen={getRotationMode=function() return 0 end,scaleBySize=function(_,v) return v end,
    getWidth=function() return 600 end,getHeight=function() return 800 end}}
package.loaded.logger={info=function() end}
package.loaded["document/document"]={}
local Plugin = require("main")
local function reader(ext,settings)
    local ui={document={file="demo."..ext,provider="mupdf",configurable={}},
        menu={registerToMainMenu=function() end},view={state={page=2}},
        doc_settings={readSetting=function() return settings.data end,
                      saveSetting=function(_,_,v) settings.data=v end}}
    local p=setmetatable({ui=ui,path="docucraft.koplugin"},{__index=Plugin})
    function p:snapshot() return {} end
    function p:layout(active) self.applied=active and self.cfg.mode or nil end
    p:init()
    p:onReaderReady()
    local menu={}
    p:addToMainMenu(menu)
    return p,menu
end
local state={}
local p,menu=reader("PDF",state)
assert(menu.docucraft_pdf and menu.docucraft_comic)
local function tap(panel,label)
    for _,row in ipairs(panel.buttons) do
        for _,btn in ipairs(row) do
            if btn.text:find(label,1,true) then return btn.callback() end
        end
    end
    error(label)
end
menu.docucraft_pdf.callback()
local pdf=shown[1]
tap(pdf,"按屏幕宽度")
assert(p.applied=="contentwidth" and closed==0 and #shown==1)
tap(pdf,"页眉")
shown[2].callback({value=7})
assert(p.cfg.all.header==7 and closed==0)
tap(pdf,"返回阅读")
assert(closed==1)
menu.docucraft_comic.callback()
local comic=shown[3]
assert(p.cfg.all.header==7)
tap(comic,"从右向左")
assert(p.applied=="rtl" and p.cfg.all.header==nil and closed==1)
local q,again=reader("pdf",state)
assert(q.applied=="rtl")
again.docucraft_pdf.callback()
tap(shown[4],"启用")
assert(q.cfg.all.header==7 and q.applied=="contentwidth")
local _,zip=reader("cbz",{})
assert(not zip.docucraft_pdf and zip.docucraft_comic)
print("panel tests passed")
local view={page_scroll=false,mode="columns"}
function view:onSetScrollMode(scroll)
    assert(not scroll or self.mode=="contentwidth","分栏状态不能提前启用滚动")
    self.page_scroll=scroll
end
local ui={view=view,document={configurable={}},doc_settings={saveSetting=function() end},
    zooming={setZoomMode=function(_,mode) view.mode=mode end,onReZoom=function() end}}
Plugin.layout({ui=ui,doc=ui.document,cfg={base={mode="contentwidth",scroll=true}}},false)
assert(view.page_scroll)
print("scroll restore passed")
