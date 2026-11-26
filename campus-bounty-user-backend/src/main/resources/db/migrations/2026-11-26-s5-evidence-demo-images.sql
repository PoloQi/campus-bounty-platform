-- S5 验收修正：演示举证与交付凭证原先指向占位外链 img.example.com，
-- 前端只认 /uploads/ 前缀，外链只能落成"查看附件"文字链。
-- 统一改为随 jar 打包的演示图（见 WebMvcConfig 的 /uploads/** classpath 兜底映射），
-- 新播种的数据已直接使用这些地址，本脚本只修历史演示库。

UPDATE t_case_evidence
SET url = '/uploads/demo-delivery-seller.svg'
WHERE url = 'https://img.example.com/demo-delivery.png';

UPDATE t_delivery
SET images = REPLACE(images, 'https://img.example.com/demo-proof.png', '/uploads/demo-delivery-seller.svg')
WHERE images LIKE '%img.example.com%';
