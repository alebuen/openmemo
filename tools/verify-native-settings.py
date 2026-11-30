"""Check the Android test vectors against an unpacked, unmodified 1.0.4.83 OTA.

Usage: python tools/verify-native-settings.py /path/to/inspection-1.0.4.83
Needs Unicorn 2.x and the offline music-profile verification scripts beside the
hash-checked stock components. No device, network, firmware writes or flashing.
"""
import json
from pathlib import Path
import struct
import sys


fixtures = Path(__file__).resolve().parents[1] / 'app/src/test/resources/native-settings'
sys.path.insert(0, str(Path(sys.argv[1]).resolve() / 'music-profile'))
import verify_native_controls as native
import verify_stock_state as stock
from unicorn.riscv_const import UC_RISCV_REG_S2, UC_RISCV_REG_S3


def fields_from_android_vector():
    frame = bytes.fromhex((fixtures / 'dashboard-frame.hex').read_text())
    assert frame[0] == 0xfa and int.from_bytes(frame[1:4], 'big') == len(frame)
    assert sum(frame[:-2]) & 65535 == int.from_bytes(frame[-2:], 'big')
    assert frame[5:7] == b'\x02\x07'
    body, fields = frame[7:-2], []
    while body:
        length = int.from_bytes(body[1:4], 'big')
        assert len(body) >= 4 + length
        fields.append((body[0], body[4:4 + length]))
        body = body[4 + length:]
    return fields


def apply_and_restore(fields, store, prior):
    vm = native.stock_vm(store, active=prior)
    msg = native.dashboard_command(vm, 7, fields)
    assert msg == 0x44
    vm.reg_write(native.R['a0'], msg)
    vm.reg_write(native.R['a1'], native.CTX)
    vm.reg_write(native.R['ra'], native.RETURN)
    native.run(vm, native.base + 0x7e8e6, native.RETURN, 6000)
    vm.reg_write(native.R['ra'], native.RETURN)
    native.run(vm, native.base + 0xc3aec, native.RETURN, 500)  # run the stock dirty-cache save
    return native.restore_c_selection(store), native.restore_c_order(store)


def check_card_names():
    vm = native.stock_vm({})
    descriptor = native.SRC + 0x1000
    vm.mem_write(native.CTX, struct.pack('<I', descriptor))
    vm.reg_write(native.R['s1'], native.CTX)
    vm.reg_write(UC_RISCV_REG_S2, 0x04376000)  # resource page already loaded by launcher
    vm.reg_write(UC_RISCV_REG_S3, 10)  # exit value of preceding ten-digit clock loop
    assets = {}
    def resolve(name, dest, *_):
        assets[native.u32(vm, dest + 12)] = stock.cstring(vm, name, 40).decode()
        return 0
    native.stub(vm, native.base + 0xcb8e4, resolve)
    native.run(vm, native.base + 0x87ff4, native.base + 0x880ba, 1000)
    assert assets == {2: 'cstyle_noti', 4: 'cstyle_stock', 6: 'cstyle_news', 8: 'cstyle_insp',
                      9: 'cstyle_todo', 10: 'cstyle_sche', 11: 'cstyle_sche', 12: 'cstyle_media', 14: 'cstyle_shortcut'}


if __name__ == '__main__':
    check_card_names()
    fields = fields_from_android_vector()
    kv = {0x4500: struct.pack('<I', 2)}
    assert apply_and_restore(fields, kv, 2) == (10, [6, 10, 4, 2])
    # Same selection, different order: an order-only edit must not reset the wake card.
    assert apply_and_restore(fields[:2] + [(5, b'[4,2,10,6]')], kv, 10) == (10, [4, 2, 10, 6])
    prior = 10
    for card in (2, 4, 6, 8, 9, 10, 12):
        assert apply_and_restore([(8, bytes([card])), (5, b'[]'), (5, json.dumps([card]).encode())], kv, prior) == (card, [card])
        prior = card
    # The Android fixture includes all 41 fields. Only the slot value was sourced from the KV fixture.
    panel = {}
    stock.write_slots(b'[1,4,3]', panel)
    assert stock.status_string(panel) == (fixtures / 'stock-status.json').read_bytes()
    print('PASS: launcher card IDs; Android frame to native settings; order-only edit; seven single-card layouts; default Quick Menu readback. Simulated storage only.')
