"""把小鹏测试用例执行器（XpengCaseRunner）的结果回填进测试用例表。

用法（在仓库根目录）：
    python3 docs/fill_xpeng_results.py photo/xpeng-runs/XPRUN_xxxx.json [docs/小鹏广州多项目拆单测试用例.xlsx] [执行人]

结果文件在照片目录的 xpeng-runs/ 下（Docker 里是 /app/photo，宿主机是仓库根的 ./photo）。
只写「测试用例」表最右边四列：实际结果、是否通过、执行人、执行日期；其他列和别的用例不动。
结论「待判定」（预期还在待澄清）在「是否通过」里留「未执行」，实际结果开头写【待判定 Qx】，等产品答复后人工判；
「未执行」（批次被停止）不覆盖已有的结果。
依赖：openpyxl。
"""
import json
import sys
from datetime import datetime

from openpyxl import load_workbook
from openpyxl.workbook.properties import CalcProperties

if len(sys.argv) < 2:
    sys.exit(__doc__)
RESULT = sys.argv[1]
XLSX = sys.argv[2] if len(sys.argv) > 2 else 'docs/小鹏广州多项目拆单测试用例.xlsx'

with open(RESULT, encoding='utf-8') as f:
    run = json.load(f)
WHO = sys.argv[3] if len(sys.argv) > 3 else '执行器 ' + run['runId']

wb = load_workbook(XLSX)
ws = wb['测试用例']
head = [c.value for c in ws[1]]
col = {name: head.index(name) + 1 for name in ('用例编号', '实际结果', '是否通过', '执行人', '执行日期')}
rows = {ws.cell(row=r, column=col['用例编号']).value: r for r in range(2, ws.max_row + 1)}

filled, missing = 0, []
for c in run['cases']:
    if c['verdict'] == '未执行':
        continue
    r = rows.get(c['id'])
    if r is None:
        missing.append(c['id'])
        continue
    lines = [f"[{run['runId']}] {c['verdict']}"] + c['lines']
    if c.get('workIds'):
        lines.append('小鹏 workId：' + '、'.join(c['workIds']) + '；订单：' + '、'.join(c.get('caseIds') or []))
    ws.cell(row=r, column=col['实际结果'], value='\n'.join(lines))
    ws.cell(row=r, column=col['是否通过'], value=c['verdict'] if c['verdict'] in ('通过', '不通过', '阻塞') else '未执行')
    ws.cell(row=r, column=col['执行人'], value=WHO)
    when = c.get('finishedAt') or run.get('finishedAt')
    if when:
        d = ws.cell(row=r, column=col['执行日期'], value=datetime.strptime(when, '%Y-%m-%d %H:%M:%S'))
        d.number_format = 'yyyy-mm-dd'
    filled += 1

wb.calculation = CalcProperties(fullCalcOnLoad=True)
wb.save(XLSX)
print(f'回填 {filled} 条到 {XLSX}' + (f'；表里没有的用例：{missing}' if missing else ''))
