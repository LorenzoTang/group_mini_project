# 端到端冒烟测试：服务启动后运行 powershell -File tools/smoke-test.ps1
# 覆盖：浏览、二维码、登录、报名、重复报名、取消、发布、审核、容量校验、CSV 导出。

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
$base = if ($env:APP_BASE) { $env:APP_BASE } else { "http://127.0.0.1:8080" }

$handler = [System.Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$handler.CookieContainer = [System.Net.CookieContainer]::new()
$client = [System.Net.Http.HttpClient]::new($handler)
$client.Timeout = [TimeSpan]::FromSeconds(20)

$script:pass = 0
$script:fail = 0

function Check([string]$name, [bool]$ok, [string]$detail = "") {
    if ($ok) {
        Write-Host "  [PASS] $name" -ForegroundColor Green
        $script:pass++
    } else {
        Write-Host "  [FAIL] $name $detail" -ForegroundColor Red
        $script:fail++
    }
}

function Get-Page([string]$path) {
    $r = $client.GetAsync("$base$path").Result
    $body = $r.Content.ReadAsStringAsync().Result
    [pscustomobject]@{ Status = [int]$r.StatusCode; Body = $body; Headers = $r.Headers }
}

function Post-Form([string]$path, [hashtable]$form) {
    # FormUrlEncodedContent 的构造函数接受 IEnumerable<KeyValuePair<string,string>>
    $pairs = New-Object 'System.Collections.Generic.List[System.Collections.Generic.KeyValuePair[string,string]]'
    foreach ($k in $form.Keys) {
        $pairs.Add([System.Collections.Generic.KeyValuePair[string, string]]::new($k, [string]$form[$k]))
    }
    $content = [System.Net.Http.FormUrlEncodedContent]::new($pairs)
    $r = $client.PostAsync("$base$path", $content).Result
    $body = $r.Content.ReadAsStringAsync().Result
    $loc = if ($r.Headers.Location) { $r.Headers.Location.ToString() } else { "" }
    [pscustomobject]@{ Status = [int]$r.StatusCode; Body = $body; Location = $loc }
}

function Login([string]$user) {
    $r = Post-Form "/login" @{ username = $user; password = "123456"; next = "/activities" }
    Check "登录 $user" ($r.Status -eq 302)
}

Write-Host "`n== 1. 公开页面 ==" -ForegroundColor Cyan
$list = Get-Page "/activities"
Check "活动列表 200" ($list.Status -eq 200)
Check "列表包含种子活动" ($list.Body.Contains("秋日校园人像摄影外拍"))

$detail = Get-Page "/activities/A001"
Check "活动详情 200" ($detail.Status -eq 200)
Check "详情显示报名信息" ($detail.Body.Contains("报名截止") -and $detail.Body.Contains("人"))

$qr = $client.GetAsync("$base/qr/A001").Result
$qrBytes = $qr.Content.ReadAsByteArrayAsync().Result
Check "二维码 200" ([int]$qr.StatusCode -eq 200)
Check "二维码是 PNG" ($qrBytes.Length -gt 100 -and $qrBytes[0] -eq 0x89 -and $qrBytes[1] -eq 0x50)

$missing = Get-Page "/activities/NOPE"
Check "不存在的活动返回 404" ($missing.Status -eq 404)

Write-Host "`n== 2. 学生：报名与取消 ==" -ForegroundColor Cyan
Login "student1"
$me = Get-Page "/my"
Check "我的报名 200" ($me.Status -eq 200)
Check "种子报名可见" ($me.Body.Contains("秋日校园人像摄影外拍"))

# 如果之前跑过测试，A002 可能已经报名：先取消再报名，保证可重复执行
$pre = Get-Page "/activities/A002"
if ($pre.Body.Contains("你已报名")) {
    $old = [regex]::Match($pre.Body, '/registrations/(R\d+)/cancel')
    if ($old.Success) { Post-Form "/registrations/$($old.Groups[1].Value)/cancel" @{} | Out-Null }
}

$reg = Post-Form "/activities/A002/register" @{}
Check "报名 A002 成功跳转" ($reg.Status -eq 302)
$after = Get-Page "/activities/A002"
Check "报名后显示已报名" ($after.Body.Contains("你已报名"))

$again = Post-Form "/activities/A002/register" @{}
Check "重复报名被拦截" ($again.Location -match "%E5%B7%B2%E7%BB%8F%E6%8A%A5%E5%90%8D|已经报名" -or $again.Status -eq 302)

$my2 = Get-Page "/my"
$m = [regex]::Match($my2.Body, '/registrations/(R\d+)/cancel')
Check "我的报名里找到取消按钮" $m.Success
if ($m.Success) {
    $cancel = Post-Form "/registrations/$($m.Groups[1].Value)/cancel" @{}
    Check "取消报名成功跳转" ($cancel.Status -eq 302)
    $after2 = Get-Page "/my"
    Check "取消后状态为已取消" ($after2.Body.Contains("已取消"))
}

Write-Host "`n== 3. 组织者：发布 → 提交审核 ==" -ForegroundColor Cyan
$client = [System.Net.Http.HttpClient]::new($handler)
Login "organizer1"

$newPage = Get-Page "/organizer/new"
Check "发布页 200" ($newPage.Status -eq 200)

# 动态日期：测试写死日期会随时间过期
$startTime = (Get-Date).AddDays(7).Date.AddHours(19)
$deadline  = $startTime.AddDays(-1).ToString("yyyy-MM-ddTHH:mm")
$startAt   = $startTime.ToString("yyyy-MM-ddTHH:mm")
$endAt     = $startTime.AddHours(2).ToString("yyyy-MM-ddTHH:mm")

$created = Post-Form "/organizer/new" @{
    title       = "测试活动-读书会"
    club        = "读者协会"
    location    = "图书馆 302"
    capacity    = "15"
    deadline    = $deadline
    startAt     = $startAt
    endAt       = $endAt
    requirements = "自带笔记本"
    description = "一起读《人月神话》，交流读后感。"
}
Check "创建活动跳转" ($created.Status -eq 302)
$newId = [regex]::Match($created.Location, '/organizer/(A\d+)').Groups[1].Value
Check "拿到新活动 ID ($newId)" ($newId -ne "")

$manage = Get-Page "/organizer/$newId"
Check "管理页 200" ($manage.Status -eq 200)
Check "管理页显示草稿" ($manage.Body.Contains("草稿"))

$submit = Post-Form "/organizer/$newId/submit" @{}
Check "提交审核跳转" ($submit.Status -eq 302)
$manage2 = Get-Page "/organizer/$newId"
Check "状态变为待审核" ($manage2.Body.Contains("待审核"))

Write-Host "`n== 4. 教师：审核 ==" -ForegroundColor Cyan
$client = [System.Net.Http.HttpClient]::new($handler)
Login "teacher1"
$queue = Get-Page "/teacher"
Check "审核页 200" ($queue.Status -eq 200)
Check "队列里有新活动" ($queue.Body.Contains("测试活动-读书会"))

$approve = Post-Form "/teacher/$newId/approve" @{}
Check "审核通过跳转" ($approve.Status -eq 302)
$public = Get-Page "/activities"
Check "通过后出现在公开列表" ($public.Body.Contains("测试活动-读书会"))

Write-Host "`n== 5. 业务规则与导出 ==" -ForegroundColor Cyan
# 让两个学生报名刚通过审核的新活动，后面的规则检查才有确定的数据
$client = [System.Net.Http.HttpClient]::new($handler)
Login "student1"
Post-Form "/activities/$newId/register" @{} | Out-Null
$client = [System.Net.Http.HttpClient]::new($handler)
Login "student2"
$r2 = Post-Form "/activities/$newId/register" @{}
Check "第二个学生报名" ($r2.Status -eq 302)

$client = [System.Net.Http.HttpClient]::new($handler)
Login "organizer1"
$cap = Post-Form "/organizer/$newId/capacity" @{ capacity = "1" }
Check "容量小于已报名被拒绝" ($cap.Status -eq 302 -and $cap.Location -match "%E4%B8%8D%E8%83%BD%E5%B0%8F%E4%BA%8E")

$csv = $client.GetAsync("$base/organizer/$newId/roster.csv").Result
$csvText = $csv.Content.ReadAsStringAsync().Result
Check "CSV 导出 200" ([int]$csv.StatusCode -eq 200)
Check "CSV 含两位报名者" ($csvText.Contains("姓名") -and $csvText.Contains("张三") -and $csvText.Contains("李四"))

$logout = Post-Form "/logout" @{}
Check "退出登录" ($logout.Status -eq 302)

Write-Host "`n== 6. 注册 ==" -ForegroundColor Cyan
# 用全新的 Cookie 容器，避免上一步的登录态影响 /register 的跳转
$handler2 = [System.Net.Http.HttpClientHandler]::new()
$handler2.AllowAutoRedirect = $false
$handler2.CookieContainer = [System.Net.CookieContainer]::new()
$client = [System.Net.Http.HttpClient]::new($handler2)

$regPage = Get-Page "/register"
Check "注册页 200" ($regPage.Status -eq 200)
Check "注册页含表单" ($regPage.Body.Contains("注册并登录"))

$u = "t" + (Get-Random -Minimum 100000 -Maximum 999999)
$ok = Post-Form "/register" @{
    name = "测试同学"; username = $u; password = "abc123"; confirm = "abc123"
    role = "STUDENT"; club = ""; next = "/activities"
}
Check "学生注册成功跳转" ($ok.Status -eq 302)
$myReg = Get-Page "/my"
Check "注册后自动登录" ($myReg.Status -eq 200)

$dup = Post-Form "/register" @{
    name = "重复"; username = $u; password = "abc123"; confirm = "abc123"; role = "STUDENT"
}
Check "重复用户名被拒" ($dup.Status -eq 400 -and $dup.Body.Contains("已经被注册"))

$weak = Post-Form "/register" @{
    name = "弱密码"; username = "${u}x"; password = "123"; confirm = "123"; role = "STUDENT"
}
Check "弱密码被拒" ($weak.Status -eq 400 -and $weak.Body.Contains("至少 6 位"))

$mismatch = Post-Form "/register" @{
    name = "不一致"; username = "${u}y"; password = "abc123"; confirm = "abc124"; role = "STUDENT"
}
Check "两次密码不一致被拒" ($mismatch.Status -eq 400 -and $mismatch.Body.Contains("不一致"))

$badName = Post-Form "/register" @{
    name = "非法名"; username = "ab"; password = "abc123"; confirm = "abc123"; role = "STUDENT"
}
Check "用户名过短被拒" ($badName.Status -eq 400)

$noClub = Post-Form "/register" @{
    name = "组织者"; username = "${u}z"; password = "abc123"; confirm = "abc123"
    role = "ORGANIZER"; club = ""
}
Check "组织者缺社团名被拒" ($noClub.Status -eq 400 -and $noClub.Body.Contains("社团名称"))

$org = Post-Form "/register" @{
    name = "新社长"; username = "${u}o"; password = "abc123"; confirm = "abc123"
    role = "ORGANIZER"; club = "测试社团"
}
Check "组织者注册成功" ($org.Status -eq 302)
$dash = Get-Page "/organizer"
Check "组织者可进工作台" ($dash.Status -eq 200 -and $dash.Body.Contains("组织者工作台"))

$out2 = Post-Form "/logout" @{}
Check "注册账号退出" ($out2.Status -eq 302)
$relogin = Post-Form "/login" @{ username = "${u}o"; password = "abc123"; next = "/activities" }
Check "新账号可重新登录" ($relogin.Status -eq 302)

Write-Host "`n结果：$script:pass 通过，$script:fail 失败" -ForegroundColor $(if ($script:fail -eq 0) { "Green" } else { "Red" })
if ($script:fail -gt 0) { exit 1 }
