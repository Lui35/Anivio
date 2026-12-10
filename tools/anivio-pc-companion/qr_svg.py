"""Minimal dependency-free ISO 18004 Byte-mode QR code generator (ECC Level M)."""

from __future__ import annotations

_VERSION_CAPACITY_BYTES_M = {
    1: 14,
    2: 26,
    3: 42,
    4: 62,
    5: 84,
    6: 106,
    7: 122,
    8: 152,
    9: 180,
    10: 213,
    11: 251,
    12: 287,
    13: 331,
    14: 362,
    15: 412,
}

# (total_codewords, ec_codewords_per_block, group1_blocks, group1_data, group2_blocks, group2_data)
_EC_TABLE_M = {
    1: (26, 10, 1, 16, 0, 0),
    2: (44, 16, 1, 28, 0, 0),
    3: (70, 26, 1, 44, 0, 0),
    4: (100, 18, 2, 32, 0, 0),
    5: (134, 24, 2, 43, 0, 0),
    6: (172, 16, 4, 27, 0, 0),
    7: (196, 18, 4, 31, 0, 0),
    8: (242, 22, 2, 38, 2, 39),
    9: (292, 22, 3, 36, 2, 37),
    10: (346, 26, 4, 43, 1, 44),
    11: (404, 30, 1, 50, 4, 51),
    12: (466, 22, 6, 36, 2, 37),
    13: (532, 22, 8, 37, 1, 38),
    14: (581, 24, 4, 40, 5, 41),
    15: (655, 24, 5, 41, 5, 42),
}

_ALIGNMENT_POSITIONS = {
    1: [],
    2: [6, 18],
    3: [6, 22],
    4: [6, 26],
    5: [6, 30],
    6: [6, 34],
    7: [6, 22, 38],
    8: [6, 24, 42],
    9: [6, 26, 46],
    10: [6, 28, 50],
    11: [6, 30, 54],
    12: [6, 32, 58],
    13: [6, 34, 62],
    14: [6, 26, 46, 66],
    15: [6, 26, 48, 70],
}


def _gf_tables():
    exp = [0] * 512
    log = [0] * 256
    x = 1
    for i in range(255):
        exp[i] = x
        log[x] = i
        x <<= 1
        if x & 0x100:
            x ^= 0x11D
    for i in range(255, 512):
        exp[i] = exp[i - 255]
    return exp, log


_GF_EXP, _GF_LOG = _gf_tables()


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _GF_EXP[_GF_LOG[a] + _GF_LOG[b]]


def _rs_generator(degree: int) -> list[int]:
    poly = [1]
    for i in range(degree):
        root = _GF_EXP[i]
        nxt = [0] * (len(poly) + 1)
        for j, coeff in enumerate(poly):
            nxt[j] ^= coeff
            nxt[j + 1] ^= _gf_mul(coeff, root)
        poly = nxt
    return poly


def _rs_remainder(data: list[int], ec_len: int) -> list[int]:
    gen = _rs_generator(ec_len)
    res = list(data) + [0] * ec_len
    for i in range(len(data)):
        factor = res[i]
        if factor != 0:
            for j in range(1, len(gen)):
                res[i + j] ^= _gf_mul(gen[j], factor)
    return res[len(data):]


def _pick_version(payload_len: int) -> int:
    for version, cap in sorted(_VERSION_CAPACITY_BYTES_M.items()):
        if payload_len <= cap:
            return version
    raise ValueError(f"QR payload too long ({payload_len} bytes)")


def _encode_codewords(payload: bytes, version: int) -> list[int]:
    total_cw, ec_len, g1_blocks, g1_data, g2_blocks, g2_data = _EC_TABLE_M[version]
    total_data_cw = g1_blocks * g1_data + g2_blocks * g2_data
    bits: list[int] = []

    def push_bits(val: int, count: int) -> None:
        for shift in range(count - 1, -1, -1):
            bits.append((val >> shift) & 1)

    push_bits(0b0100, 4)  # Byte mode
    count_bits = 8 if version < 10 else 16
    push_bits(len(payload), count_bits)
    for b in payload:
        push_bits(b, 8)

    max_bits = total_data_cw * 8
    terminator = min(4, max_bits - len(bits))
    push_bits(0, terminator)
    while len(bits) % 8 != 0:
        bits.append(0)

    data_cws = []
    for i in range(0, len(bits), 8):
        byte_val = 0
        for j in range(8):
            byte_val = (byte_val << 1) | bits[i + j]
        data_cws.append(byte_val)

    pad_bytes = (0xEC, 0x11)
    pad_idx = 0
    while len(data_cws) < total_data_cw:
        data_cws.append(pad_bytes[pad_idx % 2])
        pad_idx += 1

    data_blocks: list[list[int]] = []
    ec_blocks: list[list[int]] = []
    offset = 0
    for count, size in ((g1_blocks, g1_data), (g2_blocks, g2_data)):
        for _ in range(count):
            block = data_cws[offset:offset + size]
            offset += size
            data_blocks.append(block)
            ec_blocks.append(_rs_remainder(block, ec_len))

    interleaved: list[int] = []
    max_data = max(len(b) for b in data_blocks)
    for i in range(max_data):
        for block in data_blocks:
            if i < len(block):
                interleaved.append(block[i])
    for i in range(ec_len):
        for ec in ec_blocks:
            interleaved.append(ec[i])
    assert len(interleaved) == total_cw
    return interleaved


def _place_finder(grid, reserved, r0: int, c0: int) -> None:
    size = len(grid)
    for dr in range(-1, 8):
        for dc in range(-1, 8):
            r, c = r0 + dr, c0 + dc
            if not (0 <= r < size and 0 <= c < size):
                continue
            reserved[r][c] = True
            if dr in (-1, 7) or dc in (-1, 7):
                grid[r][c] = 0
            elif dr in (0, 6) or dc in (0, 6) or (2 <= dr <= 4 and 2 <= dc <= 4):
                grid[r][c] = 1
            else:
                grid[r][c] = 0


def _place_alignment(grid, reserved, cr: int, cc: int) -> None:
    for dr in range(-2, 3):
        for dc in range(-2, 3):
            r, c = cr + dr, cc + dc
            reserved[r][c] = True
            grid[r][c] = 1 if (max(abs(dr), abs(dc)) != 1) else 0


def _build_base_matrix(version: int):
    size = version * 4 + 17
    grid = [[0] * size for _ in range(size)]
    reserved = [[False] * size for _ in range(size)]

    _place_finder(grid, reserved, 0, 0)
    _place_finder(grid, reserved, 0, size - 7)
    _place_finder(grid, reserved, size - 7, 0)

    positions = _ALIGNMENT_POSITIONS[version]
    for r in positions:
        for c in positions:
            if not reserved[r][c]:
                _place_alignment(grid, reserved, r, c)

    for i in range(8, size - 8):
        reserved[6][i] = True
        reserved[i][6] = True
        val = 1 if i % 2 == 0 else 0
        grid[6][i] = val
        grid[i][6] = val

    reserved[size - 8][8] = True
    grid[size - 8][8] = 1  # Dark module

    for i in range(9):
        reserved[8][i] = True
        reserved[i][8] = True
    for i in range(8):
        reserved[8][size - 1 - i] = True
        reserved[size - 1 - i][8] = True

    if version >= 7:
        v_bits = _version_info_bits(version)
        for i in range(18):
            bit = (v_bits >> i) & 1
            r = i // 3
            c = size - 11 + (i % 3)
            grid[r][c] = bit
            grid[c][r] = bit
            reserved[r][c] = True
            reserved[c][r] = True

    return grid, reserved


def _bch_format_bits(mask_id: int) -> int:
    # ECC Level M = 00
    data = (0b00 << 3) | mask_id
    rem = data << 10
    poly = 0b10100110111
    for shift in range(4, -1, -1):
        if rem & (1 << (shift + 10)):
            rem ^= poly << shift
    return ((data << 10) | rem) ^ 0b101010000010010


def _version_info_bits(version: int) -> int:
    rem = version << 12
    poly = 0b1111100100101
    for shift in range(5, -1, -1):
        if rem & (1 << (shift + 12)):
            rem ^= poly << shift
    return (version << 12) | rem


def _apply_format(grid, mask_id: int) -> None:
    size = len(grid)
    fmt = _bch_format_bits(mask_id)
    coords_a = [
        (8, 0), (8, 1), (8, 2), (8, 3), (8, 4), (8, 5), (8, 7), (8, 8),
        (7, 8), (5, 8), (4, 8), (3, 8), (2, 8), (1, 8), (0, 8),
    ]
    coords_b = [
        (size - 1, 8), (size - 2, 8), (size - 3, 8), (size - 4, 8),
        (size - 5, 8), (size - 6, 8), (size - 7, 8),
        (8, size - 8), (8, size - 7), (8, size - 6), (8, size - 5),
        (8, size - 4), (8, size - 3), (8, size - 2), (8, size - 1),
    ]
    for i in range(15):
        bit = (fmt >> (14 - i)) & 1
        ra, ca = coords_a[i]
        rb, cb = coords_b[i]
        grid[ra][ca] = bit
        grid[rb][cb] = bit


def _mask_fn(mask_id: int, r: int, c: int) -> bool:
    if mask_id == 0:
        return (r + c) % 2 == 0
    if mask_id == 1:
        return r % 2 == 0
    if mask_id == 2:
        return c % 3 == 0
    if mask_id == 3:
        return (r + c) % 3 == 0
    if mask_id == 4:
        return ((r // 2) + (c // 3)) % 2 == 0
    if mask_id == 5:
        return ((r * c) % 2) + ((r * c) % 3) == 0
    if mask_id == 6:
        return (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
    return (((r + c) % 2) + ((r * c) % 3)) % 2 == 0


def _penalty(grid) -> int:
    size = len(grid)
    score = 0
    for r in range(size):
        run_len = 1
        for c in range(1, size):
            if grid[r][c] == grid[r][c - 1]:
                run_len += 1
            else:
                if run_len >= 5:
                    score += 3 + (run_len - 5)
                run_len = 1
        if run_len >= 5:
            score += 3 + (run_len - 5)

    for c in range(size):
        run_len = 1
        for r in range(1, size):
            if grid[r][c] == grid[r - 1][c]:
                run_len += 1
            else:
                if run_len >= 5:
                    score += 3 + (run_len - 5)
                run_len = 1
        if run_len >= 5:
            score += 3 + (run_len - 5)

    for r in range(size - 1):
        for c in range(size - 1):
            v = grid[r][c]
            if v == grid[r][c + 1] == grid[r + 1][c] == grid[r + 1][c + 1]:
                score += 3

    dark = sum(sum(row) for row in grid)
    total = size * size
    percent = (dark * 100) / total
    score += int(abs(percent - 50) // 5) * 10
    return score


def make_qr_matrix(text: str) -> list[list[int]]:
    payload = text.encode("utf-8")
    version = _pick_version(len(payload))
    codewords = _encode_codewords(payload, version)
    bits = []
    for cw in codewords:
        for shift in range(7, -1, -1):
            bits.append((cw >> shift) & 1)

    base_grid, reserved = _build_base_matrix(version)
    size = len(base_grid)

    bit_idx = 0
    col = size - 1
    upward = True
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if upward else range(size)
        for r in rows:
            for dc in (0, -1):
                c = col + dc
                if not reserved[r][c]:
                    base_grid[r][c] = bits[bit_idx] if bit_idx < len(bits) else 0
                    bit_idx += 1
        upward = not upward
        col -= 2

    best_grid = None
    best_score = None
    for mask_id in range(8):
        cand = [row[:] for row in base_grid]
        for r in range(size):
            for c in range(size):
                if not reserved[r][c] and _mask_fn(mask_id, r, c):
                    cand[r][c] ^= 1
        _apply_format(cand, mask_id)
        sc = _penalty(cand)
        if best_score is None or sc < best_score:
            best_score = sc
            best_grid = cand
    assert best_grid is not None
    return best_grid


def render_qr_svg(text: str, module_px: int = 8, border: int = 4) -> str:
    matrix = make_qr_matrix(text)
    dim = len(matrix) + border * 2
    px = dim * module_px
    rects = []
    for r, row in enumerate(matrix):
        for c, cell in enumerate(row):
            if cell:
                x = (c + border) * module_px
                y = (r + border) * module_px
                rects.append(f'<rect x="{x}" y="{y}" width="{module_px}" height="{module_px}"/>')
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {px} {px}" '
        f'width="{px}" height="{px}" shape-rendering="crispEdges">'
        f'<rect width="100%" height="100%" fill="#ffffff"/>'
        f'<g fill="#111111">{"".join(rects)}</g></svg>'
    )


def render_qr_ascii(text: str, border: int = 2) -> str:
    matrix = make_qr_matrix(text)
    size = len(matrix)
    padded = [[0] * (size + border * 2) for _ in range(border)]
    for row in matrix:
        padded.append([0] * border + row + [0] * border)
    padded.extend([[0] * (size + border * 2) for _ in range(border)])
    lines = []
    for r in range(0, len(padded), 2):
        line = []
        top = padded[r]
        bot = padded[r + 1] if r + 1 < len(padded) else [0] * len(top)
        for t, b in zip(top, bot):
            if t and b:
                line.append("█")
            elif t and not b:
                line.append("▀")
            elif not t and b:
                line.append("▄")
            else:
                line.append(" ")
        lines.append("".join(line))
    return "\n".join(lines)
