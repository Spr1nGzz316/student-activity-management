import { dateTime, period } from './activities.js'

// 直接从页面上的矢量码生成分享图，不把链接或报名资料发送到外部服务。
async function decodeImage(source) {
  const image = new Image()
  image.src = source
  await image.decode()
  return image
}

function lines(ctx, text, width, maxLines) {
  const rows = []
  let line = ''
  for (const char of Array.from(text)) {
    if (ctx.measureText(line + char).width > width) {
      if (rows.length === maxLines - 1) {
        while (line && ctx.measureText(line + '…').width > width) {
          line = Array.from(line).slice(0, -1).join('')
        }
        return [...rows, line + '…']
      }
      rows.push(line)
      line = ''
    }
    line += char
  }
  return [...rows, line]
}

export async function saveInvitation(svg, activity, signup) {
  const data = new XMLSerializer().serializeToString(svg)
  const modules = svg.viewBox.baseVal.width
  const qrSize = Math.floor(550 / modules) * modules
  const code = await decodeImage('data:image/svg+xml;charset=utf-8,' + encodeURIComponent(data))
  const campus = await decodeImage('/campus.svg').catch(() => null)
  const can = document.createElement('canvas')
  can.width = 1080
  can.height = 1440
  const ctx = can.getContext('2d')
  const font = (size, weight = 400) => {
    ctx.font = weight + ' ' + size + 'px "PingFang SC","Microsoft YaHei",sans-serif'
  }

  ctx.fillStyle = '#fff'
  ctx.fillRect(0, 0, can.width, can.height)
  const blue = ctx.createLinearGradient(0, 0, 1080, 480)
  blue.addColorStop(0, '#10358d')
  blue.addColorStop(0.65, '#2456ce')
  blue.addColorStop(1, '#5188ed')
  ctx.fillStyle = blue
  ctx.fillRect(0, 0, 1080, 424)
  if (campus) {
    ctx.globalAlpha = 0.26
    ctx.drawImage(campus, 702, 154, 378, 270)
    ctx.globalAlpha = 1
  }
  ctx.fillStyle = '#fff'
  font(32, 600)
  ctx.fillText('高校学生活动管理系统', 68, 80)
  ctx.textAlign = 'right'
  ctx.fillText(activity.typeName, 1012, 80, 350)
  ctx.textAlign = 'left'
  font(70, 700)
  const titleWidth = ctx.measureText(activity.name).width
  if (titleWidth > 934 && titleWidth < 1180) font(Math.floor(70 * 934 / titleWidth), 700)
  const title = lines(ctx, activity.name, 934, 3)
  title.forEach((row, i) => ctx.fillText(row, 66, 284 + (i - (title.length - 1) / 2) * 90))

  ctx.fillStyle = '#506481'
  font(33)
  ctx.fillText('时间', 68, 522)
  ctx.fillText('地点', 68, 596)
  ctx.fillStyle = '#132849'
  font(39, 600)
  ctx.fillText(period(activity), 190, 522, 820)
  const address = lines(ctx, activity.location, 820, 2)
  address.forEach((row, i) => ctx.fillText(row, 190, 596 + i * 52))

  ctx.fillStyle = '#e2e9f5'
  ctx.fillRect(68, 698, 944, 2)
  // 模块与画布像素对齐，保留四周白边，便于手机识别。
  ctx.drawImage(code, (1080 - qrSize) / 2, 716 + Math.floor((550 - qrSize) / 2), qrSize, qrSize)
  ctx.textAlign = 'center'
  ctx.fillStyle = '#163b88'
  font(47, 700)
  ctx.fillText(signup ? '扫码报名' : '扫码查看活动详情', 540, 1307)
  ctx.fillStyle = '#526680'
  font(31)
  const time = signup ? '报名截止 ' + dateTime(activity.registrationDeadline)
    : '宣传页有效至 ' + dateTime(activity.pageExpiresAt)
  ctx.fillText(time, 540, 1378)

  const blob = await new Promise(resolve => can.toBlob(resolve, 'image/png'))
  if (!blob) throw new Error('Image unavailable')
  const link = document.createElement('a')
  const filename = Array.from(activity.name).slice(0, 50).join('').replace(/[\\/:*?"<>|]/g, '_')
  link.download = filename + (signup ? '-报名.png' : '-宣传.png')
  link.href = URL.createObjectURL(blob)
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(link.href), 30000)
}
