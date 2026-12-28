import csv
P=[dict(t=float(r[1]),ball=r[2]=='true',x=float(r[5]),y=float(r[6]),pred=r[11]=='true',tx=float(r[12])) for r in csv.reader(open('res.csv'))]
hits=[k for k in range(2,len(P)-2) if all(P[j]['ball'] for j in (k-1,k,k+1)) and P[k]['y']>=P[k-1]['y'] and P[k]['y']>P[k+1]['y'] and 540<P[k]['y']<575]
import statistics
agg={}
for k in hits:
    row=[]
    for lead in (0.15,0.3,0.5,0.8,1.2):
        j=k-round(lead*30)
        if j>=0 and P[j]['pred']:
            e=P[j]['tx']-P[k]['x']; agg.setdefault(lead,[]).append(abs(e)); row.append(f"{e:+6.1f}")
        else: row.append("   -- ")
    print(f"t={P[k]['t']:5.2f} x={P[k]['x']:5.1f} |"," ".join(row))
print("max |erro| por antecedência (px na escala 360; tolerância ~45):",{k:round(max(v),1) for k,v in agg.items()})
