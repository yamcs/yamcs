import {
  AfterViewInit,
  Component,
  computed,
  DestroyRef,
  inject,
  input,
  signal,
} from '@angular/core';
import { AppearanceService } from '../../services/appearance.service';
import { ConfigService, WebsiteConfig } from '../../services/config.service';
import { Preferences } from '../../services/preferences.service';
import { YaCollapseSidebar } from './collapse-sidebar.component';

@Component({
  selector: 'ya-sidenav',
  templateUrl: './sidenav.component.html',
  styleUrl: './sidenav.component.css',
  host: {
    class: 'ya-sidenav',
    '[class.collapsed]': 'collapsed()',
    '[class.hover]': 'hover()',
    '[class.no-transition]': '!pageLoaded()',
    '[class.over]': 'over()',
    '(mouseenter)': 'onMouseEnter()',
    '(mouseleave)': 'onMouseLeave()',
    '(click)': 'onClick($event)',
  },
  imports: [YaCollapseSidebar],
})
export class YaSidenav implements AfterViewInit {
  private appearanceService = inject(AppearanceService);

  collapsed = input.required<boolean>();

  /**
   * When in small window, the sidenav is always collapsed, and
   * opens over the main content.
   *
   * We don't want to show a 'Keep expanded' action in that state.
   */
  smallWindow = this.appearanceService.smallWindow;

  pageLoaded = signal(false);
  hover = signal(false);

  /**
   * Hover intent: only open when the pointer rests on the sidebar, so that
   * passing over the edge does not cover the content.
   */
  private readonly openDelay = 150;

  /**
   * Grace period before closing, so that briefly overshooting the edge
   * does not snap the sidebar shut.
   */
  private readonly closeDelay = 300;

  private hoverTimer?: number;

  // In 'over' mode, the main content does not shift, the
  // sidenav is still considered 'mini', but renders in-full
  // over the content.
  over = computed(() => this.collapsed() && this.hover());
  collapseItem = computed(() => this.collapsed() && !this.hover());

  config: WebsiteConfig;

  constructor(
    configService: ConfigService,
    private prefs: Preferences,
  ) {
    this.config = configService.getConfig();
    inject(DestroyRef).onDestroy(() => this.clearHoverTimer());
  }

  onMouseEnter() {
    this.clearHoverTimer();
    if (!this.hover()) {
      this.hoverTimer = window.setTimeout(
        () => this.hover.set(true),
        this.openDelay,
      );
    }
  }

  onMouseLeave() {
    this.clearHoverTimer();
    if (this.hover()) {
      this.hoverTimer = window.setTimeout(
        () => this.hover.set(false),
        this.closeDelay,
      );
    }
  }

  private closeNow() {
    this.clearHoverTimer();
    this.hover.set(false);
  }

  private clearHoverTimer() {
    if (this.hoverTimer !== undefined) {
      clearTimeout(this.hoverTimer);
      this.hoverTimer = undefined;
    }
  }

  ngAfterViewInit(): void {
    // Avoid sidebar FOUC when actually collapsed
    requestAnimationFrame(() => this.pageLoaded.set(true));
  }

  toggleCollapse() {
    const collapsed = !this.collapsed();
    this.prefs.setBoolean('sidenav.collapsed', collapsed);
    if (collapsed) {
      this.closeNow(); // Close sidebar even if hovered
    }
  }

  onClick(event: MouseEvent) {
    if (!event.target) {
      return;
    }

    // If an item is clicked, close sidebar even if hovered
    if ((event.target as HTMLElement).closest('ya-sidenav-item')) {
      if (this.collapsed()) {
        this.closeNow();
      }
    }
  }
}
