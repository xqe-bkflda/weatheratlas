import json, re, urllib.request, concurrent.futures, sys, time
UA={"User-Agent":"Mozilla/5.0"}
def get(url):
    for i in range(3):
        try:
            r=urllib.request.Request(url,headers=UA)
            with urllib.request.urlopen(r,timeout=15) as f:
                return f.read().decode('utf-8','ignore')
        except Exception as e:
            time.sleep(0.5)
    return ""
base="https://www.weather.com.cn/data/city3jdata/"
china=json.loads(get(base+"china.html"))
provs=list(china.items())
print("provs",len(provs))
# provshi
city_jobs=[]
for pc,pn in provs:
    txt=get(base+f"provshi/{pc}.html")
    try: d=json.loads(txt)
    except: continue
    for cc,cn in d.items():
        city_jobs.append((pc,pn,pc+cc,cn))
print("cities",len(city_jobs))
out={}
def job(j):
    pc,pn,cc,cn=j
    txt=get(base+f"station/{cc}.html")
    try: d=json.loads(txt)
    except: return []
    return [(pn,cn,cc+sc,sn) for sc,sn in d.items()]
with concurrent.futures.ThreadPoolExecutor(16) as ex:
    for res in ex.map(job,city_jobs):
        for pn,cn,aid,sn in res:
            out[aid]=(pn,cn,sn)
print("stations",len(out))
json.dump(out,open('/root/workspace/WeatherAtlas/tools/wcn_stations.json','w'),ensure_ascii=False)
