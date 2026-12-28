import sys,glob
from PIL import Image
d=sys.argv[1];c=int(sys.argv[2]) if len(sys.argv)>2 else 3
f=[x for x in sorted(glob.glob(d+'/*.png')) if 'sheet' not in x];i=[Image.open(x).convert('RGB') for x in f];w,h=i[0].size
o=Image.new('RGB',(w*c,h*((len(i)+c-1)//c)))
for k,x in enumerate(i):o.paste(x,(k%c*w,k//c*h))
o.save(d+'/sheet.png')
