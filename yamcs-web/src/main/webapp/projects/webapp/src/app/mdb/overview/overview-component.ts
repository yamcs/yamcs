import { Component } from '@angular/core';
import { Title } from '@angular/platform-browser';
import {
  MissionDatabase,
  WebappSdkModule,
  YamcsService,
} from '@yamcs/webapp-sdk';
import { SystemTableComponent } from '../systems/system-table/system-table.component';

@Component({
  templateUrl: './overview-component.html',
  imports: [SystemTableComponent, WebappSdkModule],
})
export class OverviewComponent {
  mdb$: Promise<MissionDatabase>;

  constructor(
    readonly yamcs: YamcsService,
    title: Title,
  ) {
    title.setTitle('Mission database');
    this.mdb$ = yamcs.yamcsClient.getMissionDatabase(yamcs.instance!);
  }
}
