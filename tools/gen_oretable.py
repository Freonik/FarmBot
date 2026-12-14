import json,os,sys
W=sys.argv[1]
B=sys.argv[2] if len(sys.argv)>2 else None  # data/minecraft/worldgen/biome (for biome-limited ores)
def biomes_with(feats, dim):
    if not B: return None
    import glob
    hit=[]; total=0
    for f in sorted(glob.glob(B+'/*.json')):
        txt=open(f).read()
        ref='minecraft:ore_coal_upper"' if dim=='overworld' else 'minecraft:ore_debris_small"'
        if ref in txt: total+=1
        if any('minecraft:'+x+'"' in txt for x in feats): hit.append('minecraft:'+os.path.basename(f)[:-5])
    return hit if total and len(hit) < total/2 else None
DIMS={'overworld':(-64,319),'the_nether':(0,127)}
GROUPS={ # alias -> (dimension, placed features)
 'coal':('overworld',['ore_coal_upper','ore_coal_lower']),
 'iron':('overworld',['ore_iron_upper','ore_iron_middle','ore_iron_small']),
 'copper':('overworld',['ore_copper','ore_copper_large']),
 'gold':('overworld',['ore_gold','ore_gold_lower']),  # ore_gold_extra is badlands-only (biome modifier), not used
 'redstone':('overworld',['ore_redstone','ore_redstone_lower']),
 'lapis':('overworld',['ore_lapis','ore_lapis_buried']),
 'diamond':('overworld',['ore_diamond','ore_diamond_medium','ore_diamond_large','ore_diamond_buried']),
 'emerald':('overworld',['ore_emerald']),
 'quartz':('the_nether',['ore_quartz_nether','ore_quartz_deltas']),
 'nether_gold':('the_nether',['ore_gold_nether','ore_gold_deltas']),
 'ancient_debris':('the_nether',['ore_ancient_debris_large','ore_debris_small']),
}
def anchor(a,dmin,dtop):
    k,v=list(a.items())[0]
    return {'absolute':v,'above_bottom':dmin+v,'below_top':dtop-v}[k]
out=[]
for alias,(dim,feats) in GROUPS.items():
    dmin,dtop=DIMS[dim]; weight={y:0.0 for y in range(dmin,dtop+1)}; descr=[]; air=0.0; lo=10**9; hi=-10**9
    for pf in feats:
        p=json.load(open(f'{W}/placed_feature/{pf}.json'))
        f=json.load(open(f'{W}/feature/{p["feature"].split(":")[1]}.json'))
        cnt=1.0; hr=None
        for s in p['placement']:
            t=s['type'].split(':')[1]
            if t=='count':
                c=s['count']; cnt=c if isinstance(c,(int,float)) else (c['min_inclusive']+c['max_inclusive'])/2
            elif t=='rarity_filter': cnt=1.0/s['chance']
            elif t=='height_range': hr=s['height']
        a=anchor(hr['min_inclusive'],dmin,dtop); b=anchor(hr['max_inclusive'],dmin,dtop); typ=hr['type'].split(':')[1]; plateau=hr.get('plateau',0)
        size=f['size']; air=max(air,f.get('discard_chance_on_air_exposure',0.0))
        ys=range(a,b+1)
        if typ=='uniform': dens={y:1.0/(b-a+1) for y in ys}
        else:
            mid=(a+b)/2; half=(b-a-plateau)/2
            raw={y:(1.0 if abs(y-mid)<=plateau/2 else max(0.0,1-(abs(y-mid)-plateau/2)/max(half,1))) for y in ys}
            tot=sum(raw.values()); dens={y:raw[y]/tot for y in ys}
        for y,d in dens.items():
            if dmin<=y<=dtop: weight[y]+=cnt*size*d
        lo=min(lo,max(a,dmin)); hi=max(hi,min(b,dtop))
        descr.append(f'{pf}: {typ} {a}..{b}{" plateau "+str(plateau) if plateau else ""}, count {cnt:g}, size {size}, air-discard {f.get("discard_chance_on_air_exposure",0.0):g}')
    peak=max(weight,key=lambda y:(weight[y],-abs(y)))
    floor=dmin+6; ceil=48 if dim=='overworld' else dtop-8
    ug={y:w for y,w in weight.items() if floor<=y<=ceil}
    lava={'overworld':-54,'the_nether':31}[dim]
    m=max(ug.values())
    cand=sorted(y for y,w in ug.items() if w>=0.98*m)
    pref=[y for y in cand if y>=lava+5] or cand
    best=pref[len(pref)//2]
    # Below the overworld cave-lava level (-54) only if it is clearly better: use lava+1 (-53) unless the
    # ore weight at 'best' is more than 15 % higher than at -53.
    gain=None
    if dim=='overworld' and best<lava+1 and weight.get(lava+1,0)>0:
        gain=weight[best]/weight[lava+1]-1
        if gain<=0.15: best=lava+1
    print(alias,'gain vs lava+1:',gain,file=sys.stderr)
    out.append((alias,dim,lo,hi,peak,best,air,descr,biomes_with(feats, dim)))
    print(alias,dim,lo,hi,'peak',peak,'best',best,'air',air,file=sys.stderr)
for o in out: print(json.dumps(o))
