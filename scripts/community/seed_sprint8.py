"""Sprint 8 社区演示数据播种（走真实 HTTP 接口，不直接 INSERT 业务表）。

为什么不用 SQL 直插：
  点赞数 / 收藏数 / 热度分都是写入时增量维护的，直接 INSERT 明细表会让计数与明细对不上，
  跑一次完整性校验就露馅。

幂等：
  帖子按正文判重；点赞、收藏先读 liked/favorited 再决定要不要发请求；评论按「作者 + 正文」判重。
  因此重复执行只补缺，不会把已点的赞翻回去。
"""
import json
import urllib.request
import urllib.error

BASE = "http://localhost:8081"
PASSWORD = "2351233qaz"

IMG_TRACK = "/uploads/3e26b60f-266e-4df3-accc-e4c3415646cb.jpg"
IMG_STUDY = "/uploads/ba4c5bf2-6dfe-4ff0-9699-3f923f59ca70.jpg"
IMG_CANTEEN = "/uploads/76f430ec-4b8e-4774-adb3-d64184bd5e3b.jpg"
IMG_GINKGO = "/uploads/f7615e5c-c8cf-4852-bcc5-c86e9c96aadc.jpg"

ACCOUNTS = [
    # 指定的两个账号：阿漆是主视角，PoloQi 是互动方
    ("2764495668@qq.com", None),
    ("PoloQi", None),
    # 补充的同学账号：都是真名风格，不带 test / demo
    ("chenyu2333", "陈屿"),
    ("wenyan1122", "温言"),
    ("shaoyc", "邵一川"),
    ("zhongwan", "钟晚"),
]


def call(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req) as resp:
            payload = json.loads(resp.read().decode())
    except urllib.error.HTTPError as err:
        payload = json.loads(err.read().decode() or "{}")
        return None, payload
    return payload.get("data"), payload


def login(username):
    data, _ = call("POST", "/api/auth/login", body={"username": username, "password": PASSWORD})
    return (data["token"], data["userId"]) if data else (None, None)


def register_or_login(username, nickname):
    if nickname:
        _, payload = call("POST", "/api/auth/register", body={
            "username": username, "password": PASSWORD,
            "confirmPassword": PASSWORD, "nickname": nickname,
        })
        print(f"  注册 {username} -> {nickname}" if payload.get("code") == 0
              else f"  已存在 {username}（{payload.get('message')}），直接登录")
    return login(username)


def create_post(token, content, images=None, tags=None):
    items, _ = call("GET", "/api/community/posts/mine", token)
    for item in items or []:
        if item["content"].strip() == content.strip():
            print(f"  已存在 #{item['id']}：{content[:16]}…")
            return item["id"]
    data, payload = call("POST", "/api/community/posts", token, {
        "content": content, "images": images, "tags": tags,
    })
    if not data:
        raise RuntimeError(f"发帖失败：{payload}")
    print(f"  发帖 #{data['id']}：{content[:18]}…")
    return data["id"]


def ensure_like(token, post_id):
    detail, _ = call("GET", f"/api/community/posts/{post_id}", token)
    if detail and detail.get("liked"):
        return False
    call("POST", f"/api/community/posts/{post_id}/like", token, {})
    return True


def ensure_favorite(token, post_id):
    detail, _ = call("GET", f"/api/community/posts/{post_id}", token)
    if detail and detail.get("favorited"):
        return False
    call("POST", f"/api/community/posts/{post_id}/favorite", token, {})
    return True


def ensure_comment(token, user_id, post_id, content, reply_to=None):
    items, _ = call("GET", f"/api/community/posts/{post_id}/comments", token)
    for item in items or []:
        if item["authorId"] == user_id and item["content"].strip() == content.strip():
            return item["id"]
    data, payload = call("POST", f"/api/community/posts/{post_id}/comments", token,
                         {"content": content, "replyToId": reply_to})
    if not data:
        raise RuntimeError(f"评论失败：{payload}")
    return data["id"]


def main():
    print("== 账号 ==")
    users = {}
    for username, nickname in ACCOUNTS:
        token, user_id = register_or_login(username, nickname)
        if not token:
            raise RuntimeError(f"登录失败：{username}")
        users[username] = (token, user_id)
    aqi, aqi_id = users["2764495668@qq.com"]
    polo, polo_id = users["PoloQi"]
    chen, chen_id = users["chenyu2333"]
    wen, wen_id = users["wenyan1122"]
    shao, shao_id = users["shaoyc"]
    zhong, zhong_id = users["zhongwan"]

    print("== 帖子 ==")
    track = create_post(aqi, "六点半的操场，跑完三公里正好赶上这场日落。今晚还去，配速随意，跑完一起拉伸。",
                        IMG_TRACK, "运动,组队")
    study = create_post(aqi, "图书馆三楼靠窗那排今天空着两个位置，插座够用。期末周打算在这儿常驻，"
                             "有想一起自习的可以坐旁边，互相盯着不容易走神。", IMG_STUDY, "学习,自习,组队")
    canteen = create_post(polo, "东区食堂这周加了小份窗口，十块钱出头能吃饱，晚课前不用一路小跑了。"
                                "菜可以自己选两样，比固定套餐灵活。", IMG_CANTEEN, "校园生活,食堂")
    ginkgo = create_post(chen, "银杏大道今天下午的光特别好，路过随手拍了几张。周末想约两三个人一起扫街，"
                               "从教学楼那边走到湖边，拍完可以去喝东西。", IMG_GINKGO, "摄影,组队")
    create_post(wen, "求组队：高数期末想把课后题完整过一遍，暂定每周三晚上七点，图书馆二楼讨论区。"
                     "我负责整理错题，缺两个能坚持下来的。", None, "学习,考研")
    experience = create_post(shao,
                             "把上学期数学的复习方式整理一下，给同样在准备考研的同学参考。\n"
                             "一、先做真题定位。不要一上来就刷全书，先按年份做两套，把错题按知识点归类，"
                             "你会发现自己反复卡住的地方其实就那么三四个。\n"
                             "二、讲义只跟一本。换书的时间成本远高于换来的那点新鲜感，选定之后至少走完一轮再谈补充。\n"
                             "三、每周留半天专门重做错题。只看不写是没有用的，手写一遍才知道哪一步真的断了。\n"
                             "四、别把每天的时间排满。我试过连续三周每天十小时，第四周直接崩了，恢复花了一周多。"
                             "现在固定六个半小时，反而稳定。\n"
                             "五、找一个能互相报进度的人。不用互相讲题，只要每天晚上说一句今天做了什么就够了。\n"
                             "以上都是个人经验，不一定适合所有人，挑着看。", None, "学习,考研")
    create_post(zhong, "在三教 203 捡到一张校园卡，姓陈，照片是短头发。已经交到教学楼一楼值班室了，"
                       "认识的帮忙转告一下。", None, "失物招领")
    create_post(polo, "出两样闲置：一盏护眼台灯（用了半年，三档调光），一个 87 键机械键盘（红轴）。"
                      "都在宿舍，可以当面看，价格好商量。", None, "二手,闲置")

    print("== 互动 ==")
    liked = 0
    for token, target in ((polo, track), (chen, track), (wen, track), (shao, track), (zhong, track),
                          (polo, study), (chen, study), (shao, study), (polo, ginkgo)):
        liked += 1 if ensure_like(token, target) else 0
    favorite = 0
    for token, target in ((chen, track), (polo, study), (wen, track), (shao, experience)):
        favorite += 1 if ensure_favorite(token, target) else 0

    c1 = ensure_comment(chen, chen_id, track, "我也在，六点半操场见，穿灰色外套。")
    ensure_comment(aqi, aqi_id, track, "好，我在起点那根灯柱下面等。", c1)
    c2 = ensure_comment(wen, wen_id, study, "三楼几点关门？上次去被赶上来了。")
    ensure_comment(aqi, aqi_id, study, "平时十点，期末周会延到十点半，保安会提前十分钟提醒。", c2)
    c3 = ensure_comment(aqi, aqi_id, canteen, "小份窗口在哪个位置，上次去没找到。")
    ensure_comment(polo, polo_id, canteen, "进门右手边第三个窗口，队伍短的那条。", c3)
    ensure_comment(zhong, zhong_id, ginkgo, "周末可以，我带长焦，正好试试新镜头。")

    print(f"  本次新增点赞 {liked} 次、收藏 {favorite} 次，评论已按正文去重")
    print(f"  帖子 ID：操场 {track} / 自习 {study} / 食堂 {canteen} / 银杏 {ginkgo}")


if __name__ == "__main__":
    main()
