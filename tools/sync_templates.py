import shutil, pathlib, sys
root = pathlib.Path('/root/workspace/WeatherAtlas')
src = root / 'exports/templates'
dst = root / 'app/src/main/assets/wa_templates'
dst.mkdir(parents=True, exist_ok=True)
if not src.exists():
    print('templates dir missing'); sys.exit(0)
for p in src.glob('*.html'):
    shutil.copyfile(p, dst / p.name)
    print('copied', p.name, p.stat().st_size)
