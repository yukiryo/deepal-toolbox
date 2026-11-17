# IPv6 普通设备发现验证

```powershell
& .\work\tools\dotnet\dotnet.exe run --project .\work\ipv6-discovery-tests\Ipv6DiscoveryTests.csproj
```

`red-feature.log` 先确认该功能尚未实现；建立API契约后，`red-behavior.log` 为1/15（14个实际行为失败）。首次实现后原15项全部通过。审查随后新增Android接口过滤后可能省略`dev`的输出格式，`android-filter-red.log` 为15/16，仅新用例失败；修复后当前 `green-results.log` 为16/16，原15项仍全部通过。

真实网络夹具仅使用本机IPv6回环：自有TCP监听器、刚关闭的自有TCP端口（实际收到拒绝）和自有UDP DNS-SD响应器。活动探测在这些测试中禁用了默认备用端口，因此不会连接用户其它本地服务。其余候选、接口、邻居表和权限限制均由确定性夹具提供，没有扫描真实局域网或访问5037。

覆盖通用非ADB服务的PTR/SRV/AAAA链路、按接口隔离同名服务与fe80地址、缺失scope和多播/未指定地址过滤、TTL/缓存清理、Windows邻居表88字节行和8字节表头、Android邻居状态与网卡过滤（含过滤后无dev的输出）、活动响应后才列为在线、邻居权限拒绝时保留DNS-SD成果、取消释放传输、16并发上限，以及缺少接口时不发起全网搜索。

## 运行范围

公开入口为 `new Ipv6DeviceSearch().SearchAsync(subnet, adbServices, devices, progress, token)`；`LastNotice`说明邻居权限、发现不可用、候选/时间预算或无法确认所属网卡等限制。`NetworkSubnet.InterfaceIndex`必须大于0。

- 使用所选网卡的IPv4/IPv6 mDNS传输，枚举DNS-SD类型并直接查询常见类型及三类ADB服务。
- Windows通过只读GetIpNetTable2取得已知IPv6邻居；结构定义对照本机Windows SDK `netioapi.h` 的MIB_IPNET_ROW2/MIB_IPNET_TABLE2，读取后FreeMibTable。没有设置、删除或刷新邻居记录。
- Android仅运行系统已有的 `/system/bin/ip -6 neigh show dev <所选接口>`；权限不允许时不会提权或绕过，显示限制并继续服务发现。前端须在raw搜索期间持有MulticastLock。
- 新DNS-SD响应和邻居记录只作为候选，Ping或有限TCP响应成功/明确拒绝后才列为在线。一般服务不被当作ADB。
- 最多确认1024个候选，16并发，整体10秒预算。没有枚举IPv6地址空间；防火墙隐藏、休眠、未公布服务且不在系统可读邻居中的设备仍可能无法发现。
- 缓存中的ADB全局IPv6备用地址只有在匹配所选接口本机IPv6前缀时才被探测；无法确认归属会提示，此处只筛选候选记录。链路本地地址必须保留匹配的scope。
- 上述网卡筛选不等于物理出口绑定：全局/ULA IPv6的实际主动探测与ADB连接仍遵循系统路由，多网卡重叠路由时不保证出口固定。

这些测试不代替Android实际运行、真实组播网络或深蓝L06实车验收。
