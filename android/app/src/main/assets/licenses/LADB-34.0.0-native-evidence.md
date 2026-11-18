# 所选 LADB 34.0.0 原生程序证据

仅针对 LADB 固定提交 `e11b862cb4a984c6b3eccadf765b1e4dc2ab9cdd` 的两份原生程序。文件 SHA-256 见 `../deps.json`。没有使用 lzhiyong 35.0.2 的链接清单推断这里的依赖。

两份 ELF 的 `DT_NEEDED` 都只有 `libm.so`、`libdl.so`、`libc.so`。二进制字符串检查均发现一组 libusb 实现标识：

```
libusb v%u.%u.%u.%u%s
libusb_init
libusb_get_device_list
usbi_io_init
usbi_hotplug_process
usbi_handle_transfer_completion
usbi_handle_transfer_cancellation
usbi_sanitize_device
```

这一组包含 libusb 内部实现，而非只有 ADB 外层调用错误文字；结合没有外部 libusb 动态依赖，可支持原生程序静态包含 libusb 实现的结论。因此，libusb 的 LGPL 对应源码与重新链接材料缺口是真实且尚未解决的。

尚未确认 libselinux 或 libsepol 已被链接：没有找到库名称、`policydb`、`avtab` 或 `sepol_*` 等实现标识。`selinuxfs`、`/sys/fs/selinux` 等路径本身不足以证明存在 libselinux；不加边界的 `sepol` 子串命中了 Brotli 内置词典，不能作为证据。未找到标识也不构成“确认没有链接”的证明。

因此，已下载的 SELinux / libsepol 许可和原始源码保留为参考材料，不把它们列为 LADB34 已确认依赖；不再用另一套 35.0.2 构建清单支撑此结论。
