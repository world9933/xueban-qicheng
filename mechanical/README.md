# 机身与四角承托前面板

![前面板背部和四角承托位置](../images/supports.png)

此处集中保留 V3 四角承托候选。屏幕、PCB 和主板的预览几何用于检查空间关系，不能当作加工零件。

| 文件 | 用途 |
| --- | --- |
| [整机预览](assembly-preview.glb) | 在支持 glTF 的查看器或 Blender 里检查装配关系 |
| [七盘总工程](enclosure-v3.3mf) | 用 Bambu Studio 查看摆放和参数。第 4 盘是 P05 前面板与四个承托垫 |
| [P05 单盘工程](front-panel/P05.3mf) | 已包含一块面板和四块相同的垫块 |
| [前面板 STEP](front-panel/panel.step) · [STL](front-panel/panel.stl) | 毫米单位的几何交换和网格文件 |
| [承托垫 STEP](front-panel/support.step) · [STL](front-panel/support.stl) | 单个垫块的实体和网格 |

3MF 记录的切片软件为 Bambu Studio 02.08.02.61，配置为 Bambu Lab P1S、0.4 mm 喷嘴、Bambu PLA Basic、纹理 PEI 板。P05 层高为 0.20 mm。原切片记录估算一盘约用料 61.26 g，耗时约 2 小时 54 分钟。

安装前还需核对实物 PCB 边缘、排线、元件和玻璃高度。不要混用早期八盘版的压片、面板和本版承托件。仓库未提供预切片 G-code。
