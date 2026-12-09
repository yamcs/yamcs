import { Component } from '@angular/core';
import { Title } from '@angular/platform-browser';
import { ActivatedRoute } from '@angular/router';
import { SpaceSystem, WebappSdkModule, YamcsService } from '@yamcs/webapp-sdk';
import { Observable, switchMap, tap } from 'rxjs';
import { MarkdownComponent } from '../../../shared/markdown/markdown.component';
import { SystemTableComponent } from '../system-table/system-table.component';

@Component({
  templateUrl: './system.component.html',
  styleUrl: './system.component.css',
  imports: [MarkdownComponent, SystemTableComponent, WebappSdkModule],
})
export class SystemComponent {
  system$: Observable<SpaceSystem>;

  constructor(
    route: ActivatedRoute,
    readonly yamcs: YamcsService,
    title: Title,
  ) {
    // This component is reused when navigating between systems
    this.system$ = route.paramMap.pipe(
      switchMap((params) =>
        yamcs.yamcsClient.getSpaceSystem(
          yamcs.instance!,
          params.get('qualifiedName')!,
        ),
      ),
      tap((system) => title.setTitle(system.name)),
    );
  }

  getExportURL(system: SpaceSystem) {
    return this.yamcs.yamcsClient.getSpaceSystemDownloadURL(
      this.yamcs.instance!,
      system.qualifiedName,
    );
  }

  /**
   * History entries loaded from XTCE only have a message
   */
  isStructuredHistory(system: SpaceSystem) {
    return !!system.history?.some((entry) => entry.version);
  }
}
