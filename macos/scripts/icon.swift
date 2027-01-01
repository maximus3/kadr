import AppKit
for size in [16,32,128,256,512] {
    for scale in [1,2] {
        let n=size*scale
        let image=NSBitmapImageRep(bitmapDataPlanes:nil,pixelsWide:n,pixelsHigh:n,bitsPerSample:8,samplesPerPixel:4,hasAlpha:true,isPlanar:false,colorSpaceName:.deviceRGB,bytesPerRow:0,bitsPerPixel:0)!
        NSGraphicsContext.current=NSGraphicsContext(bitmapImageRep:image)
        let ctx=NSGraphicsContext.current!.cgContext
        ctx.scaleBy(x:CGFloat(n)/48,y:CGFloat(n)/48)
        let box=NSBezierPath(roundedRect:NSRect(x:4,y:4,width:40,height:40),xRadius:9,yRadius:9)
        NSGradient(starting:NSColor(srgbRed:0.87,green:1,blue:0.53,alpha:1),ending:NSColor(srgbRed:0.69,green:0.9,blue:0.25,alpha:1))!.draw(in:box,angle:-90)
        NSColor(srgbRed:0.065,green:0.08,blue:0.085,alpha:1).setFill()
        NSBezierPath(rect:NSRect(x:12,y:13,width:5.5,height:22)).fill()
        let k=NSBezierPath()
        k.move(to:NSPoint(x:19,y:24))
        for p in [[28,35],[36,35],[27,24],[36,13],[28,13]] { k.line(to:NSPoint(x:p[0],y:p[1])) }
        k.close();k.fill()
        NSGraphicsContext.current=nil
        let name="icon_\(size)x\(size)"+(scale==2 ? "@2x":"")+".png"
        try image.representation(using:.png,properties:[:])!.write(to:URL(fileURLWithPath:".build/Kadr.iconset/"+name))
    }
}
func chunk(_ code:String,_ data:Data) -> Data {
    var length = UInt32(data.count+8).bigEndian
    return Data(code.utf8) + Data(bytes:&length,count:4) + data
}
let codes = ["icp4","ic11","icp5","ic12","ic07","ic13","ic08","ic14","ic09","ic10"]
var contents = Data()
for (i,code) in codes.enumerated(){
    let size = [16,32,128,256,512][i/2]
    let name="icon_\(size)x\(size)"+(i%2==1 ? "@2x":"")+".png"
    contents += chunk(code,try Data(contentsOf:URL(fileURLWithPath:".build/Kadr.iconset/"+name)))
}
try chunk("icns",contents).write(to:URL(fileURLWithPath:".build/Kadr.icns"))
