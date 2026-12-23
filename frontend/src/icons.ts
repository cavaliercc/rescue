import type { App } from 'vue'
import {
  ArrowRight, Cellphone, ChatDotSquare, ChatLineRound, CircleCheckFilled, CircleCloseFilled, CirclePlus,
  CopyDocument, DataBoard, Document, DocumentAdd, Expand, Fold, Key, Loading, LocationInformation, MagicStick,
  Moon, Odometer, Plus, Refresh, Search, Setting, Share, Stamp, Sunny, SwitchButton, Tickets, UploadFilled, User, Van,
  VideoPlay, Warning, WarningFilled,
} from '@element-plus/icons-vue'

/**
 * 模板里直接写 <Van />、或按名字字符串用（如侧栏菜单的 icon: 'Van'）的图标，要在这里登记，漏了会显示空白。
 * 在组件里自己 import 的不用。以前是把近 300 个图标全部打进首屏。
 */
const ICONS = {
  ArrowRight, Cellphone, ChatDotSquare, ChatLineRound, CircleCheckFilled, CircleCloseFilled, CirclePlus,
  CopyDocument, DataBoard, Document, DocumentAdd, Expand, Fold, Key, Loading, LocationInformation, MagicStick,
  Moon, Odometer, Plus, Refresh, Search, Setting, Share, Stamp, Sunny, SwitchButton, Tickets, UploadFilled, User, Van,
  VideoPlay, Warning, WarningFilled,
}

export function registerIcons(app: App) {
  for (const [name, icon] of Object.entries(ICONS)) app.component(name, icon)
}
