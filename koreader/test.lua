package.path = "docucraft.koplugin/?.lua;" .. package.path
local crop = require("docucraft_crop")
local function sample(x,y)
    if x==0 and y==0 then return 0 end
    if y==4 or y==94 or y==95 then return 100 end
    if x>=10 and x<90 and y>=20 and y<80 then return 20 end
    return 255
end
local function check(opts, l,t,r,b, pixel)
    local box = crop.detect(100,100,pixel or sample,opts)
    assert(box.x0==l and box.y0==t and box.x1==r and box.y1==b,
        table.concat({box.x0,box.y0,box.x1,box.y1},","))
end
check({auto=true,header=6,footer=6,pad=2},8,18,92,82)
check({auto=true,header=6},0,20,100,96)
check({auto=true},0,0,100,100,function() return 255 end)
check({left=3,right=4,header=5,footer=6},3,5,96,94)
check({auto=true,left=2,right=3,header=6,footer=6},12,20,87,80)
check({auto=true},0,0,100,100,function() return 0 end)
print("crop tests passed")
