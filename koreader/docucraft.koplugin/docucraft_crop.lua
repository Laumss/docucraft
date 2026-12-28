local Crop = {}

-- Skip headers and footers, then reject isolated pixels using row and column counts. End coordinates are exclusive.
function Crop.detect(w, h, pixel, opts)
    local function pct(n, v) return math.floor(n*(v or 0)/100 + 0.5) end
    local top, bottom = pct(h, opts.header), h-pct(h, opts.footer)
    local l,t,r,b = 0,top,w,bottom
    if opts.auto then
        local cols, rows = {}, {}
        for y=top,bottom-1 do
            for x=0,w-1 do
                if pixel(x,y) < (opts.threshold or 225) then
                    cols[x] = (cols[x] or 0)+1
                    rows[y] = (rows[y] or 0)+1
                end
            end
        end
        local function bounds(counts, n, span)
            local first,last = n,0
            for i,count in pairs(counts) do
                if count >= math.max(2,math.floor(span/300)) then
                    first,last = math.min(first,i),math.max(last,i+1)
                end
            end
            return first,last
        end
        local x0,x1 = bounds(cols,w,h)
        local y0,y1 = bounds(rows,h,w)
        -- Avoid magnifying blank pages, small page numbers or isolated marks.
        if x1-x0 >= w*0.12 and y1-y0 >= h*0.12 then
            local pad = pct(math.min(w,h),opts.pad)
            l,r = math.max(0,x0-pad), math.min(w,x1+pad)
            t,b = math.max(top,y0-pad), math.min(bottom,y1+pad)
        end
    end
    local left,right = l+pct(w,opts.left), r-pct(w,opts.right)
    if right-left >= w*0.1 then l,r = left,right end
    return {x0=l,y0=t,x1=r,y1=b}
end

return Crop
