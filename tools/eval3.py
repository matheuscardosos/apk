import csv,sys
T=[dict(ball=r[2]=='true',x=float(r[5]),y=float(r[6])) for r in csv.reader(open('truth.csv'))]
P=[dict(pred=r[1]=='true',tx=float(r[2])) for r in csv.reader(open('res.csv'))]
hits=[k for k in range(2,len(T)-2) if all(T[j]['ball'] for j in (k-1,k,k+1)) and T[k]['y']>=T[k-1]['y'] and T[k]['y']>T[k+1]['y'] and 540<T[k]['y']<575]
bins=[(0,60),(60,120),(120,250),(250,500),(500,1200)]
agg={b:[] for b in bins}; prev=0
for k in hits:
    # caminho vertical restante de cada quadro até a batida k
    rem=0
    for j in range(k-1,prev,-1):
        if not T[j]['ball'] or not T[j+1]['ball']: break
        rem+=abs(T[j+1]['y']-T[j]['y'])
        if P[j]['pred']:
            for b in bins:
                if b[0]<=rem<b[1]: agg[b].append(abs(P[j]['tx']-T[k]['x']))
    prev=k
print(sys.argv[1],' '.join(f"{b[0]}-{b[1]}px:{max(v):.0f}/{sum(v)/len(v):.0f}" for b,v in agg.items() if v))
