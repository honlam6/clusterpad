#!/usr/bin/env python3
import io, struct
from PIL import Image, ImageDraw, ImageFont
import repack

def load_assets(blob):
    fw = repack.Firmware(blob)
    return fw, {a[0].split('/')[-1]: (a[0], a[1], a[2]) for a in fw.assets}

def render(blob, page_name, outfile):
    fw, amap = load_assets(blob)
    root = repack.parse_ui(fw.get_asset(page_name))
    canvas = Image.new('RGBA', (1280, 480), (255, 255, 255, 255))
    def get_img(name):
        if name not in amap: return None
        full, off, size = amap[name]
        return Image.open(io.BytesIO(fw.get_asset(full))).convert('RGBA')
    def hexcol(s, default=(0,0,0,255)):
        if not s: return default
        s=s.lstrip('#')
        if len(s)==6: return (int(s[0:2],16), int(s[2:4],16), int(s[4:6],16), 255)
        if len(s)==8: return (int(s[2:4],16), int(s[4:6],16), int(s[6:8],16), int(s[0:2],16))
        return default
    def walk(node, ox=0, oy=0):
        yield node, ox, oy
        for c in node.children:
            yield from walk(c, ox + node.x if node.typ == 'view' else ox, oy + node.y if node.typ == 'view' else oy)
    fonts = {}
    for n, ox, oy in walk(root):
        n_x, n_y = n.x + ox, n.y + oy
        d = dict(n.props)
        if n.typ in ('window',): continue
        if d.get('visible') == 'false': continue
        if n.typ == 'image':
            im = get_img(d.get('image',''))
            if im:
                w = n.w or im.width; h = n.h or im.height
                if (w,h) != im.size: im = im.resize((max(1,w), max(1,h)))
                canvas.alpha_composite(im, (n_x, n_y))
        elif n.typ == 'view':
            bg = d.get('style:normal:bg_color')
            if bg:
                draw = ImageDraw.Draw(canvas)
                r = int(d.get('style:normal:round_radius','0') or 0)
                draw.rounded_rectangle([n_x,n_y,n_x+n.w,n_y+n.h], radius=r, fill=hexcol(bg))
        elif n.typ == 'label':
            text = d.get('text','')
            if not text: continue
            size = int(d.get('style:normal:font_size','20') or 20)
            fn = d.get('style:normal:font_name','default')
            fpath = 'font_default.ttf' if fn == 'default' else 'font_%s.ttf' % fn
            key=(fpath,size)
            if key not in fonts:
                try: fonts[key]=ImageFont.truetype(fpath, size)
                except Exception: fonts[key]=ImageFont.load_default()
            f=fonts[key]
            col=hexcol(d.get('style:normal:text_color','#000000'))
            draw=ImageDraw.Draw(canvas)
            tw=draw.textlength(text, font=f)
            al=d.get('style:normal:text_align_h','left')
            x=n_x
            if al=='center': x=n_x+(n.w-tw)/2
            elif al=='right': x=n_x+n.w-tw
            draw.text((x,n_y), text, font=f, fill=col)
    canvas.convert('RGB').save(outfile)
    print('saved', outfile)

orig = open('update.bin','rb').read()
demo = open('update_demo.bin','rb').read()
page='assets/default/raw/ui/driving_page.bin'
render(orig, page, 'preview_orig.png')
render(demo, page, 'preview_demo.png')
