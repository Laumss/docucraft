local WidgetContainer = require("ui/widget/container/widgetcontainer")
local UIManager = require("ui/uimanager")
local ButtonDialog = require("ui/widget/buttondialog")
local SpinWidget = require("ui/widget/spinwidget")
local InfoMessage = require("ui/widget/infomessage")
local Dispatcher = require("dispatcher")
local Screen = require("device").screen
local Document = require("document/document")
local Crop = require("docucraft_crop")
local logger = require("logger")

local Plugin = WidgetContainer:extend{ name="docucraft", is_doc_only=true }
local key = "docucraft_v1"
local function defaults()
    return { mode="content", all={auto=true, pad=1, threshold=225} }
end

function Plugin:onDispatcherRegisterActions()
    Dispatcher:registerAction("docucraft_panel", {
        category="none", event="DocuCraftPanel", title="DocuCraft · 当前阅读模式", paging=true,
    })
end

function Plugin:init()
    local doc = self.ui.document
    local ext = doc.file:lower():match("%.([^%.]+)$")
    if doc.provider ~= "mupdf" or not ({pdf=true,cbz=true,cbr=true})[ext] then return end
    self.is_pdf = ext=="pdf"
    self.doc, self.cache, self.scope = doc, {}, "all"
    self:onDispatcherRegisterActions()
    self.ui.menu:registerToMainMenu(self)
    logger.info("DocuCraft ready", ext)
end

function Plugin:addToMainMenu(menu)
    if self.is_pdf then
        menu.docucraft_pdf = {
            sorting_hint="tools", text="DocuCraft · PDF 优化",
            callback=function() self:onDocuCraftPanel("pdf") end,
        }
    end
    menu.docucraft_comic = {
        sorting_hint="tools", text="DocuCraft · 漫画",
        callback=function() self:onDocuCraftPanel("comic") end,
    }
end

function Plugin:onReaderReady()
    if not self.doc then return end
    local saved = self.ui.doc_settings:readSetting(key)
    if not saved or not saved.active then
        -- Keep the active crop and restore state when migrating single-profile settings.
        local old = saved or defaults()
        local comic = not self.is_pdf or old.mode=="ltr" or old.mode=="rtl" or old.mode=="long"
        saved = {active=comic and "comic" or "pdf",pdf=defaults(),comic=defaults()}
        saved[saved.active] = old
    end
    self.profiles = saved
    self.cfg = saved[saved.active]
    if self.cfg.enabled then self:apply() end
end

function Plugin:onSaveSettings()
    if self.profiles then self.ui.doc_settings:saveSetting(key, self.profiles) end
end

function Plugin:blocked()
    local c = self.doc.configurable
    return c.text_wrap == 1 or c.page_opt == 1 or (c.auto_straighten or 0)>0
        or (c.white_threshold or 255) ~= 255
end

function Plugin:bounds(page)
    if self.cache[page] then return self.cache[page] end
    local opts = self.cfg[page%2==0 and "even" or "odd"] or self.cfg.all
    local size = self.doc:getNativePageDimensions(page)
    local w,h = size.w,size.h
    local bb
    if opts.auto then
        -- Sample a thumbnail only. Bypass optimization paths that request the bounding box again.
        local tile = Document.renderPage(self.doc,page,nil,math.min(1,640/math.max(w,h)),0,1,1,false)
        bb = tile.bb
        w,h = bb:getWidth(),bb:getHeight()
    end
    local box = Crop.detect(w,h,function(x,y) return bb:getPixel(x,y):getColor8().a end,opts)
    box.x0,box.x1 = box.x0*size.w/w,box.x1*size.w/w
    box.y0,box.y1 = box.y0*size.h/h,box.y1*size.h/h
    if page%64==0 then self.cache={} end
    self.cache[page] = box
    logger.info("DocuCraft crop",page,box.x0,box.y0,box.x1,box.y1)
    return box
end

function Plugin:attach()
    if self.wrapper then return end
    local original = self.doc.getPageBBox
    self.previous = rawget(self.doc,"getPageBBox")
    self.wrapper = function(doc,page)
        if self.cfg.enabled and not self:blocked() then
            local ok,box = pcall(self.bounds,self,page)
            if ok then return box end
            logger.warn("DocuCraft crop failed",box)
        end
        return original(doc,page)
    end
    self.doc.getPageBBox = self.wrapper
end

function Plugin:onCloseDocument()
    if self.wrapper and self.doc.getPageBBox == self.wrapper then
        self.doc.getPageBBox = self.previous
    end
    self.wrapper = nil
end

-- Save only the book settings we change. Leave manual crops, contrast and dithering intact.
function Plugin:snapshot()
    local ui,z,c = self.ui,self.ui.zooming,self.doc.configurable
    return {
        mode=z.zoom_mode, trim=c.trim_page, scroll=ui.view.page_scroll,
        direction=c.zoom_direction, writing=c.writing_direction,
        vertical=z.zoom_direction_vertical, bottom=z.zoom_bottom_to_top,
        h=z.zoom_overlap_h, v=z.zoom_overlap_v, factor=z.kopt_zoom_factor,
        saved_factor=ui.doc_settings:readSetting("kopt_zoom_factor"),
        rotation=Screen:getRotationMode(),
    }
end

function Plugin:layout(active)
    local ui,z,c = self.ui,self.ui.zooming,self.doc.configurable
    local base = self.cfg.base
    local mode = active and self.cfg.mode or base.mode
    local split = mode=="ltr" or mode=="rtl"
    local long = mode=="long"
    c.trim_page = active and 0 or base.trim
    c.writing_direction,c.zoom_direction = base.writing,base.direction
    z.zoom_direction_vertical,z.zoom_bottom_to_top = base.vertical,base.bottom
    z.zoom_overlap_h,z.zoom_overlap_v = base.h,base.v
    z.kopt_zoom_factor,c.zoom_factor = base.factor,base.factor
    ui.doc_settings:saveSetting("kopt_zoom_factor",base.saved_factor)
    if split or long then
        c.writing_direction = mode=="rtl" and 1 or 0
        c.zoom_direction = mode=="rtl" and 1 or 6
        z.zoom_direction_vertical,z.zoom_bottom_to_top = true,false
        z.zoom_overlap_h,z.zoom_overlap_v = 0,5
        mode = split and "columns" or "contentwidth"
    end
    local scroll = not (split or long) and base.scroll
    c.page_scroll = scroll and 1 or 0
    if not scroll and ui.view.page_scroll then ui.view:onSetScrollMode(false) end
    if split then z:setNumberOf("columns",2,0) end
    z:setZoomMode(mode,true)
    if scroll and not ui.view.page_scroll then ui.view:onSetScrollMode(true) end
    z:onReZoom()
    UIManager:setDirty(ui,"full")
    logger.info("DocuCraft layout",mode,z.zoom)
end

function Plugin:apply()
    if self:blocked() then
        UIManager:show(InfoMessage:new{text="请先关闭重排、页面优化、自动纠偏并恢复默认白色阈值。"})
        return
    end
    self.cfg.base = self.cfg.base or self:snapshot()
    self.cfg.enabled = true
    self.cache = {}
    self:attach()
    self:layout(true)
    self:onSaveSettings()
end

function Plugin:disable()
    if self.cfg.base then
        self.cfg.enabled = false
        self:onCloseDocument()
        self:layout(false)
        if self.cfg.rotated then self.ui.view:onSetRotationMode(self.cfg.base.rotation) end
        self.cfg.base,self.cfg.rotated = nil,nil
    end
    self:onSaveSettings()
end

local function copy(t)
    local out = {}
    for k,v in pairs(t) do out[k]=v end
    return out
end

local function panelDialog(path,title,rows)
    local HorizontalGroup = require("ui/widget/horizontalgroup")
    local HorizontalSpan = require("ui/widget/horizontalspan")
    local ImageWidget = require("ui/widget/imagewidget")
    local TextBoxWidget = require("ui/widget/textboxwidget")
    return ButtonDialog:new{
        heading=title, buttons=rows,
        init=function(self)
            local size = Screen:scaleBySize(22)
            local gap = Screen:scaleBySize(6)
            self.width = math.floor(math.min(Screen:getWidth(),Screen:getHeight())*0.9)
            self._added_widgets = {HorizontalGroup:new{
                not_focusable=true, align="center",
                ImageWidget:new{file=path.."/ic_conversion.png",width=size,height=size,alpha=true,is_icon=true},
                HorizontalSpan:new{width=gap},
                TextBoxWidget:new{text=self.heading,face=self.info_face,width=self.width-size-6*gap},
            }}
            ButtonDialog.init(self)
        end,
    }
end

local names = {pdf="PDF 优化",comic="漫画"}

function Plugin:onDocuCraftPanel(kind)
    if not self.profiles then return end
    local profiles = self.profiles
    kind = names[kind] and kind or profiles.active
    local scope,dialog = "all",nil
    local function activate()
        if profiles.active~=kind and not self:blocked() then
            self:disable()
            profiles.active,self.cfg = kind,profiles[kind]
        end
        self:apply()
    end

    local function refresh()
        local cfg = profiles[kind]
        local opts = cfg[scope] or cfg.all
        local enabled = cfg.enabled
        local function button(text,fn)
            return {text=text,callback=function()
                fn()
                -- Refresh in place after the button finishes handling the event.
                UIManager:nextTick(refresh)
            end}
        end
        local function mark(cond,text) return (cond and "✓ " or "")..text end
        local function edit(k,v)
            cfg[scope] = cfg[scope] or copy(cfg.all)
            cfg[scope][k] = v
            activate()
        end
        local function number(label,k,max,help,min)
            local value = opts[k] or 0
            local suffix = k=="threshold" and "" or "%"
            return {text=label.." "..value..suffix,callback=function()
                UIManager:show(SpinWidget:new{
                    title_text=label, info_text=help, value=value, value_min=min or 0, value_max=max,
                    value_step=1, value_hold_step=5,ok_text="应用",
                    callback=function(spin)
                        edit(k,spin.value)
                        UIManager:nextTick(refresh)
                    end,
                })
            end}
        end
        local function selectScope(id,label)
            return button(mark(scope==id,label),function() scope=id end)
        end
        local function mode(id,label)
            return button(mark(cfg.mode==id,label),function()
                cfg.mode=id
                activate()
            end)
        end
        local function reset()
            if profiles.active==kind then self:disable() end
            profiles[kind],scope=defaults(),"all"
            if profiles.active==kind then self.cfg=profiles[kind] end
            self:onSaveSettings()
        end
        local current = self.cfg.enabled and names[profiles.active] or "KOReader 原始设置"
        local title = "DocuCraft · "..names[kind].."   第 "..self.ui.view.state.page.." 页   当前生效："..current
        local rows = {
            {button(enabled and "暂停并恢复原来视图" or "启用"..names[kind],function()
                if enabled then self:disable() else activate() end
            end),button("重置本模式的设置",reset)},
        }
        local function add(...) rows[#rows+1]={...} end
        local function comicModes()
            add(mode("ltr","双页漫画从左向右读"),mode("rtl","双页漫画从右向左读"))
            add(mode("long","长图按屏幕宽度分段阅读"))
        end
        if kind=="comic" then comicModes() end
        add(mode("content","完整显示一页"),mode("contentwidth","按屏幕宽度显示"),mode("contentheight","按屏幕高度显示"))
        if kind=="pdf" then
            add(mode("ltr","双栏文章先读左栏"),mode("rtl","双栏文章先读右栏"))
        end
        add(selectScope("all","全书默认裁边"),selectScope("odd","单独调奇数页"),selectScope("even","单独调偶数页"))
        add(button("自动裁掉白边："..(opts.auto and "已开启" or "已关闭"),function() edit("auto",not opts.auto) end),
            button("奇偶页都用全书默认裁边",function()
                cfg.odd,cfg.even,scope=nil,nil,"all"
                activate()
            end))
        if opts.auto then
            add(number("裁边后保留空白","pad",10,"按页面短边的百分比保留空白。数值越大，内容周围留白越多。"),
                number("白边亮度阈值","threshold",254,"亮度达到这个值的像素视为空白。调低可去掉浅灰边，调高可保留浅色细节。",80))
        end
        add(number(kind=="pdf" and "从顶部裁掉页眉" or "裁掉顶部","header",35,"按原页高度的百分比从顶部裁掉，在检测白边之前生效。"),
            number(kind=="pdf" and "从底部裁掉页脚" or "裁掉底部","footer",35,"按原页高度的百分比从底部裁掉，在检测白边之前生效。"))
        add(number("从左侧再裁掉","left",35,"按原页宽度的百分比从左侧裁掉，在检测白边之后生效。"),
            number("从右侧再裁掉","right",35,"按原页宽度的百分比从右侧裁掉，在检测白边之后生效。"))
        add(button("旋转屏幕 90°",function()
            if not enabled then activate() end
            if cfg.enabled then
                cfg.rotated=true
                self.ui.view:onSetRotationMode((Screen:getRotationMode()+1)%4)
            end
        end),{text="返回阅读",callback=function() UIManager:close(dialog) end})
        if dialog then
            dialog.buttons=rows
            dialog.heading=title
            dialog:reinit()
            UIManager:setDirty("all","ui")
        else
            dialog=panelDialog(self.path,title,rows)
            UIManager:show(dialog)
        end
    end
    refresh()
    return true
end

return Plugin
