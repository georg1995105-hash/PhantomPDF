"""Place unmodified application content into a consistent catalog artwork layout."""
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter
src, out = map(Path, sys.argv[1:3])
out.mkdir(parents=True, exist_ok=True)
W,H=1080,1920
fonts=Path('/usr/share/fonts/truetype/dejavu')
def font(size,bold=False):
    return ImageFont.truetype(str(fonts/('DejaVuSans-Bold.ttf' if bold else 'DejaVuSans.ttf')),size)
labels=[
 ('01-library','Документы\nв одном месте','PDF, Office, фото и другие форматы'),
 ('02-reader','Удобное чтение\nPDF','Масштаб, поиск и закладки'),
 ('04-scanner','Сканер\nдокументов','Границы, перспектива и экспорт'),
 ('03-pdf-tools','Инструменты\nдля PDF','Объединение, страницы, защита'),
 ('05-notes','Заметки\nпод рукой','Текст и вложения без регистрации'),
 ('06-selection','Управляйте\nдокументами','Выбор нескольких файлов и удаление'),
]
for idx,(name,headline,subtitle) in enumerate(labels,1):
    raw=Image.open(src/(name+'.png')).convert('RGB')
    assert raw.size==(1080,1920), raw.size
    # Only system status/navigation bars are omitted from the presentation.
    shot=raw.crop((0,88,1080,1868))
    # No recoloring, redrawing, or modification of the actual app interface.
    shot_w=852
    shot_h=round(shot.height*shot_w/shot.width)
    shot=shot.resize((shot_w,shot_h),Image.Resampling.LANCZOS)
    bg=Image.new('RGB',(W,H),'#0b111f')
    halo=Image.new('RGB',(W,H),'#0b111f')
    hd=ImageDraw.Draw(halo)
    hd.ellipse((-420,220,1500,1750),fill='#1b3454')
    hd.ellipse((250,500,1400,1450),fill='#213e69')
    halo=halo.filter(ImageFilter.GaussianBlur(235))
    bg=Image.blend(bg,halo,.68)
    d=ImageDraw.Draw(bg)
    mark=Image.open('store/rustore/icon.png').convert('RGB').resize((47,47),Image.Resampling.LANCZOS)
    logo_mask=Image.new('L',mark.size,0)
    ImageDraw.Draw(logo_mask).rounded_rectangle((0,0,46,46),radius=11,fill=255)
    bg.paste(mark,(74,67),logo_mask)
    d.text((138,91),'PDF PRO',font=font(28,True),fill='#b8c9e5',anchor='lm')
    d.text((1002,91),f'{idx:02d} / 06',font=font(23),fill='#94a9c9',anchor='rm')
    d.multiline_text((74,155),headline,font=font(68,True),fill='#f5f7ff',spacing=3)
    d.text((77,332),subtitle,font=font(29),fill='#b5c7e3')
    x=(W-shot_w)//2;y=421
    shadow=Image.new('RGBA',(W,H));sd=ImageDraw.Draw(shadow)
    sd.rounded_rectangle((x-17,y-13,x+shot_w+17,y+shot_h+22),radius=48,fill=(0,0,0,190))
    bg=Image.alpha_composite(bg.convert('RGBA'),shadow.filter(ImageFilter.GaussianBlur(30)))
    d=ImageDraw.Draw(bg)
    d.rounded_rectangle((x-9,y-9,x+shot_w+9,y+shot_h+9),radius=38,fill='#0c1320',outline='#47668f',width=3)
    mask=Image.new('L',shot.size,0);ImageDraw.Draw(mask).rounded_rectangle((0,0,shot.width-1,shot.height-1),radius=29,fill=255)
    bg.paste(shot,(x,y),mask)
    bg.convert('RGB').save(out/f'{idx:02d}-{name[3:]}.jpg',quality=95,optimize=True)
    assert (out/f'{idx:02d}-{name[3:]}.jpg').stat().st_size<3_000_000
