"""Extend the pinned upstream GeoSite list without replacing existing entries."""
import hashlib
import os
from pathlib import Path
import sys
from urllib.request import urlopen

NAME = "geosite-ru-only-202612031053.dat"
URL = "https://github.com/runetfreedom/russia-blocked-geosite/releases/download/202612031053/geosite-ru-only.dat"
SIZE = 6536423
SHA256 = "69782578f110505fb73264de452757129ecafa96595e2198039880f7298078f2"


def decode_varint(data, position):
    value = 0
    for shift in range(0, 35, 7):
        byte = data[position]
        position += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, position
    raise ValueError("Invalid GeoSite varint")


def encode_varint(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def field(data, position):
    tag, position = decode_varint(data, position)
    size, start = decode_varint(data, position)
    assert tag == 10 and size > 0 and start + size <= len(data)
    return start, start + size


def entries(data):
    result = {}
    offset = 0
    while offset < len(data):
        start, end = field(data, offset)
        payload = data[start:end]
        first, last = field(payload, 0)
        result[payload[first:last]] = (data[offset:end], payload[last:])
        offset = end
    return result


def supplement(cache):
    path = cache / NAME
    if not path.exists():
        with urlopen(URL, timeout=60) as response:
            data = response.read(SIZE + 1)
        assert len(data) == SIZE and hashlib.sha256(data).hexdigest() == SHA256
        path.write_bytes(data)
    data = path.read_bytes()
    assert len(data) == SIZE and hashlib.sha256(data).hexdigest() == SHA256
    return entries(data)[b"RU-BLOCKED"][0]


def complete(path, cache):
    data = path.read_bytes()
    known = entries(data)
    additions = []
    if b"RU" not in known:
        # Keep the existing preset identifier and use upstream's Russian resources.
        payload = b"\x0a\x02RU" + known[b"CATEGORY-RU"][1]
        additions.append(b"\x0a" + encode_varint(len(payload)) + payload)
    if b"RU-BLOCKED" not in known:
        additions.append(supplement(cache))
    if additions:
        temporary = path.with_suffix(".completed")
        temporary.write_bytes(data + b"".join(additions))
        os.replace(temporary, path)


if __name__ == "__main__":
    complete(Path(sys.argv[1]), Path(sys.argv[2]))
