# Use only for authorized, no-new-cost course validation. No Git operations.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ipaddress]$Server,
    [Parameter(Mandatory)][string]$IdentityFile,
    [string]$InterfaceAlias,
    [ValidateSet('45m','2h','4h','Continuous')][string]$Duration='45m',
    [switch]$Disable,
    [switch]$Status
)
$ErrorActionPreference = 'Stop'
if ($Status -and $Disable) { throw 'Choose one of -Status or -Disable' }
if ($Server.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork) { throw 'IPv4 required' }
$identity = (Resolve-Path -LiteralPath $IdentityFile).Path
$opts = @('-i',$identity,'-o','BatchMode=yes','-o','PreferredAuthentications=publickey',
          '-o','IdentitiesOnly=yes','-o','IdentityAgent=none','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=15')
if ($InterfaceAlias) {
    $local = (Get-NetIPAddress -AddressFamily IPv4 -InterfaceAlias $InterfaceAlias -AddressState Preferred |
        Select-Object -First 1).IPAddress
    if (!$local) { throw 'No local IPv4 address found' }
    $opts += @('-o',"BindAddress=$local")
}
$remote = "root@$($Server.IPAddressToString)"
function Invoke-PrivateSsh([string]$RemoteScript,[string]$StdinText) {
    $encoded = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes($RemoteScript.Replace([string][char]13,'') + [char]10))
    $StdinText | ssh.exe @opts $remote "bash /dev/fd/3 3< <(printf %s $encoded | base64 -d)"
    if ($LASTEXITCODE -ne 0) { throw '雨云未确认操作完成，请先查状态，不要直接重试。' }
}
if ($Status) {
    Invoke-PrivateSsh @'
set -eu
cd /opt/activity
{ test -d map-pilot-usage && grep -qF './map-pilot-usage:/var/lib/activity-map-usage' compose.yaml; } || { echo 'new-pilot-version-not-deployed'; exit 1; }
f=map-pilot/pilot
if ! test -f "$f"; then echo disabled; exit; fi
test "$(wc -l < "$f")" -eq 5 || { echo disabled-invalid-config; exit; }
mode=$(sed -n '1p' "$f")
if ! sed -n '2p' "$f" | grep -Eq '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' \
  || ! sed -n '3p' "$f" | grep -qx admin \
  || ! sed -n '4,5p' "$f" | grep -Ec '^[A-Za-z0-9]{16,64}$' | grep -qx 2; then echo disabled-invalid-config; exit; fi
case "$mode" in
  continuous) echo enabled-continuous ;;
  *) if ! printf '%s' "$mode" | grep -Eq '^[0-9]{10}$'; then echo disabled-invalid-config
     elif test "$mode" -le "$(date +%s)"; then echo disabled-expired
     elif test "$mode" -gt "$(( $(date +%s) + 14400 ))"; then echo disabled-invalid-expiry
     else date -u -d "@$mode" '+enabled-until %Y-%m-%d %H:%M:%S UTC'
     fi ;;
esac
'@ ''
    return
}
if ($Disable) {
    Invoke-PrivateSsh @'
set -eu
cd /opt/activity/map-pilot
flock -w 10 .pilot.lock rm -f -- pilot
echo disabled
'@ ''
    return
}
if ([Threading.Thread]::CurrentThread.ApartmentState -ne 'STA') { throw '请用 Windows PowerShell -STA 启动窗口。' }
Add-Type -AssemblyName PresentationFramework
$markup = [xml]@'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
 xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" Title="雨云 · 高德管理员试用"
 Width="505" SizeToContent="Height" ResizeMode="NoResize" WindowStartupLocation="CenterScreen" FontSize="14">
 <StackPanel Margin="23">
  <TextBlock FontSize="19" FontWeight="SemiBold" Text="开启管理员地图试用" />
  <TextBlock Margin="0,8,0,12" TextWrapping="Wrap" Text="只对 admin 账号启用。请先核对该 Web Key 在当前网站的授权与费用。两个值只通过 SSH 传入雨云，不写入聊天或本机文件。"/>
  <TextBlock Text="试用时长" /><ComboBox Name="DurationPicker" Margin="0,4,0,12" Height="31">
   <ComboBoxItem Content="45 分钟" /><ComboBoxItem Content="2 小时" />
   <ComboBoxItem Content="4 小时" /><ComboBoxItem Content="持续开启，直到手动关闭" />
  </ComboBox>
  <TextBlock Text="Web 端 JS API Key" /><DockPanel Margin="0,4,0,10">
   <Button Name="PasteKey" DockPanel.Dock="Right" Padding="13,4" Margin="8,0,0,0" Content="粘贴 Web Key" />
   <PasswordBox Name="KeyBox" Height="32" MaxLength="64" />
  </DockPanel>
  <TextBlock Text="配套安全密钥" /><DockPanel Margin="0,4,0,10">
   <Button Name="PasteCode" DockPanel.Dock="Right" Padding="13,4" Margin="8,0,0,0" Content="粘贴安全密钥" />
   <PasswordBox Name="CodeBox" Height="32" MaxLength="64" />
  </DockPanel>
  <CheckBox Name="Rights" Margin="0,3,0,8" Content="已核实试用授权，且不会新增费用" />
  <TextBlock Name="Notice" Foreground="#A12620" TextWrapping="Wrap" MinHeight="24" />
  <StackPanel Orientation="Horizontal" HorizontalAlignment="Right" Margin="0,8,0,0">
   <Button Content="取消" IsCancel="True" Padding="15,5" Margin="0,0,8,0" />
   <Button Name="OpenPilot" Content="确认开启" IsDefault="True" Padding="15,5" />
  </StackPanel>
 </StackPanel>
</Window>
'@
$window=[Windows.Markup.XamlReader]::Load([System.Xml.XmlNodeReader]::new($markup))
$keyBox=$window.FindName('KeyBox'); $codeBox=$window.FindName('CodeBox')
$notice=$window.FindName('Notice'); $picker=$window.FindName('DurationPicker')
$durations=@('45m','2h','4h','Continuous')
$picker.SelectedIndex=[Array]::IndexOf($durations,$Duration)
function Paste-PrivateBox($box) {
    try {
        $value = [Windows.Clipboard]::GetText().Trim()
        if ($value -cnotmatch '^[A-Za-z0-9]{16,64}$') { $notice.Text='剪贴板里的值格式不符，请重新复制。'; return }
        $box.Password=$value
        $notice.Text=''
        $null=$box.Focus()
    } catch { $notice.Text='现在无法读取剪贴板，请重新复制后再粘贴。' }
    finally { $value=$null }
}
$window.FindName('PasteKey').Add_Click({ Paste-PrivateBox $keyBox })
$window.FindName('PasteCode').Add_Click({ Paste-PrivateBox $codeBox })
$window.FindName('OpenPilot').Add_Click({
    if (!$window.FindName('Rights').IsChecked) { $notice.Text='请先核实权益和费用。'; return }
    if ($keyBox.Password -cnotmatch '^[A-Za-z0-9]{16,64}$' -or $codeBox.Password -cnotmatch '^[A-Za-z0-9]{16,64}$' -or $keyBox.Password -ceq $codeBox.Password) {
        $notice.Text='请检查两项是否完整，Web Key 和安全密钥不能相同。'; return
    }
    $window.DialogResult=$true
})
if (!$window.ShowDialog()) { return }
$key=$keyBox.Password; $code=$codeBox.Password
$keyBox.Clear(); $codeBox.Clear()
$mode=$durations[$picker.SelectedIndex]
$inputLines=$null
try {
    $script = @'
set -eu
umask 077
test -d /opt/activity/map-pilot-usage
grep -qF './map-pilot-usage:/var/lib/activity-map-usage' /opt/activity/compose.yaml
cd /opt/activity/map-pilot
exec 9>.pilot.lock
flock -n 9
if test -e pilot; then
    current=$(sed -n '1p' pilot)
    if ! printf '%s' "$current" | grep -Eq '^[0-9]{10}$' || test "$current" -gt "$(date +%s)"; then
        echo 'pilot-already-present; check status or close first' >&2
        exit 1
    fi
fi
IFS= read -r mode
mode=${mode%$(printf '\r')}
case "$mode" in
    45m) minutes=45 ;;
    2h) minutes=120 ;;
    4h) minutes=240 ;;
    Continuous) minutes=0 ;;
    *) exit 1 ;;
esac
generation=$(cat /proc/sys/kernel/random/uuid)
tmp=$(mktemp .pilot.XXXXXXXX)
trap 'rm -f -- "$tmp"' EXIT
if test "$minutes" -eq 0; then
    printf 'continuous\n' > "$tmp"
else
    date -u -d "+$minutes minutes" +%s > "$tmp"
fi
printf '%s\nadmin\n' "$generation" >> "$tmp"
tr -d '\r' >> "$tmp"
test "$(wc -l < "$tmp")" -eq 5
sed -n '4,5p' "$tmp" | LC_ALL=C grep -Ec '^[A-Za-z0-9]{16,64}$' | grep -qx 2
chown root:10001 "$tmp"
chmod 640 "$tmp"
if test "$minutes" -gt 0; then
    systemd-run --quiet --collect --unit="activity-map-expire-$generation" --on-active="${minutes}min" \
      flock -w 10 /opt/activity/map-pilot/.pilot.lock sh -c 'p=/opt/activity/map-pilot/pilot; if test -f "$p" && test "$(sed -n "2p" "$p")" = "$1"; then rm -f -- "$p"; fi' _ "$generation"
fi
mv -T -- "$tmp" pilot
printf 'enabled-%s\n' "$mode"
'@
    $inputLines = "$mode`n$key`n$code"
    Invoke-PrivateSsh $script $inputLines
    Write-Host "打开 https://$($Server.IPAddressToString)/ 登录后，在活动的签到管理中打开设置"
} finally {
    $key = $code = $inputLines = $null
}
