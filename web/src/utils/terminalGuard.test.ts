import { describe, it, expect } from 'vitest'
import { isDangerousCommand } from './terminalGuard'

describe('终端危险命令检测', () => {
  it('识别删除与磁盘操作', () => {
    expect(isDangerousCommand('rm -rf /tmp/x')).toBe(true)
    expect(isDangerousCommand('  rm -r build')).toBe(true)
    expect(isDangerousCommand('mkfs.ext4 /dev/sdb1')).toBe(true)
    expect(isDangerousCommand('dd if=/dev/zero of=/dev/sda')).toBe(true)
    expect(isDangerousCommand('shutdown -h now')).toBe(true)
    expect(isDangerousCommand('reboot')).toBe(true)
    expect(isDangerousCommand('chmod -R 777 /')).toBe(true)
  })

  it('普通命令不误报', () => {
    expect(isDangerousCommand('ls -la')).toBe(false)
    expect(isDangerousCommand('df -h')).toBe(false)
    expect(isDangerousCommand('systemctl status nginx')).toBe(false)
    expect(isDangerousCommand('echo rm -rf')).toBe(false)
  })
})
