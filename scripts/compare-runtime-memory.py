"""Compare scoped CI snapshots, not energy, leak freedom or statistical improvement."""
import argparse
import hashlib
import json
import pathlib
import re
import zipfile

parser=argparse.ArgumentParser()
parser.add_argument('baseline',type=pathlib.Path)
parser.add_argument('candidate',type=pathlib.Path)
parser.add_argument('--baseline-run',required=True)
parser.add_argument('--candidate-run',required=True)
parser.add_argument('--output',type=pathlib.Path,required=True)
args=parser.parse_args()

def snapshots(path):
    rows={}
    with zipfile.ZipFile(path) as archive:
        for info in archive.infolist():
            name=info.filename
            if not (name.endswith('/meminfo-release.txt') or '/vpn-memory/' in name and name.endswith('.txt')):
                continue
            assert info.file_size<2*1024*1024
            raw=archive.read(info).decode('utf-8',errors='replace')
            pss=re.search(r'TOTAL PSS:\s*(\d+)',raw)
            rss=re.search(r'TOTAL RSS:\s*(\d+)',raw)
            assert pss and rss, f'Missing memory totals in {name}'
            scope='release-home' if name.endswith('meminfo-release.txt') else 'debug-active/'+pathlib.PurePosixPath(name).stem
            rows[scope]={'pssKiB':int(pss[1]),'rssKiB':int(rss[1])}
    assert rows
    return rows

before=snapshots(args.baseline);after=snapshots(args.candidate)
result={
    'baselineRun':args.baseline_run,'candidateRun':args.candidate_run,
    'baselineArchiveSha256':hashlib.sha256(args.baseline.read_bytes()).hexdigest(),
    'candidateArchiveSha256':hashlib.sha256(args.candidate.read_bytes()).hexdigest(),
    'scope':'API 36 x86_64 CI emulator. Independent runs, one snapshot per case; not a controlled energy/leak/soak benchmark.',
    'energy':'NOT MEASURED: no physical device or power monitor',
    'rows':[{'case':key,'before':before.get(key),'after':after.get(key)} for key in sorted(before.keys()|after.keys())]
}
args.output.parent.mkdir(parents=True,exist_ok=True)
args.output.write_text(json.dumps(result,indent=2)+'\n')
for row in result['rows']:
    print(row['case'], 'before PSS KiB:',(row['before'] or {}).get('pssKiB'), 'after PSS KiB:',(row['after'] or {}).get('pssKiB'))
