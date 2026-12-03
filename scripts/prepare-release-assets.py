"""Prepare private CI artifacts from actual Gradle metadata; never publish a release."""
import hashlib
import json
import os
import pathlib
import re
import shutil

root = pathlib.Path(__file__).resolve().parents[1]
source = root / 'app/build/outputs/apk/external/release'
metadata = json.loads((source / 'output-metadata.json').read_text())
elements = metadata['elements']
versions = {(e['versionName'], e['versionCode']) for e in elements}
assert len(versions) == 1, 'Mixed APK versions'
version, code = versions.pop()
assert re.fullmatch(r'\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?', version)
assert metadata['applicationId'] == 'com.signet.client.external'
destination = root / 'dist/release-assets'
destination.mkdir(parents=True, exist_ok=True)
rows = []
for element in elements:
    filters = element['filters']
    abi = next((f['value'] for f in filters if f['filterType'] == 'ABI'), 'universal')
    assert abi in ('arm64-v8a', 'armeabi-v7a', 'x86_64', 'universal')
    filename = element['outputFile']
    assert pathlib.Path(filename).name == filename
    target = destination / f'signet-external-{version}-{abi}.apk'
    shutil.copyfile(source / filename, target)
    with target.open('rb') as stream:
        checksum = hashlib.sha256()
        while block := stream.read(1024 * 1024):
            checksum.update(block)
        digest = checksum.hexdigest()
    rows.append(dict(file=target.name, abi=abi, sha256=digest, bytes=target.stat().st_size))
assert {r['abi'] for r in rows} == {'arm64-v8a', 'armeabi-v7a', 'x86_64', 'universal'}
(destination / 'SHA256SUMS.txt').write_text(''.join(f"{r['sha256']}  {r['file']}\n" for r in rows))
(destination / 'build-metadata.json').write_text(json.dumps(dict(package=metadata['applicationId'], versionName=version, versionCode=code, assets=rows), indent=2) + '\n')
arm64 = root / 'dist/universal-arm64'
arm64.mkdir(parents=True, exist_ok=True)
row = next(r for r in rows if r['abi'] == 'arm64-v8a')
name = f'Signet-Universal-{version}-arm64-v8a.apk'
shutil.copyfile(destination / row['file'], arm64 / name)
(arm64 / 'SHA256SUMS.txt').write_text(f"{row['sha256']}  {name}\n")
if os.environ.get('GITHUB_OUTPUT'):
    with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
        output.write(f'version={version}\nversion-code={code}\n')
print(f'Prepared {version} ({code}), {len(rows)} APKs; no release published')
