import csv,glob,statistics as st,collections
for f in sorted(glob.glob('*.csv')):
    d=collections.defaultdict(list)
    for w,v,i,x in csv.reader(open(f)):
        if int(i)>=0: d[w,int(v)].append(int(x))
    print('==',f)
    for (w,v),x in sorted(d.items()):
        k=1 if 'bytes' in w else 1e6
        q=st.quantiles(x,n=4) if len(x)>3 else [x[0]]*3
        print(f'{w:18} v{v} n={len(x):3} медиана={st.median(x)/k:10.3f} Q1={q[0]/k:10.3f} Q3={q[2]/k:10.3f} мин={min(x)/k:.3f} макс={max(x)/k:.3f}', 'байт' if k==1 else 'мс')
