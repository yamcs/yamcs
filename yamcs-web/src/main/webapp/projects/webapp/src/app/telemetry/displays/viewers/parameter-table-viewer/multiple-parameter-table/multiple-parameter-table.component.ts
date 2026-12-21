import { SelectionModel } from '@angular/cdk/collections';
import {
  ChangeDetectorRef,
  Component,
  EventEmitter,
  Input,
  OnChanges,
  OnDestroy,
  OnInit,
  Output,
  ViewChild,
} from '@angular/core';
import { MatTableDataSource } from '@angular/material/table';
import {
  Parameter,
  ParameterValue,
  Synchronizer,
  WebappSdkModule,
  YaColumnChooser,
  YaColumnInfo,
  YamcsService,
} from '@yamcs/webapp-sdk';
import { BehaviorSubject, combineLatest, Subscription } from 'rxjs';
import { ParameterTableBuffer } from '../ParameterTableBuffer';
import { ParameterTable } from '../ParameterTableModel';

@Component({
  selector: 'app-multiple-parameter-table',
  templateUrl: './multiple-parameter-table.component.html',
  styleUrl: './multiple-parameter-table.component.css',
  imports: [WebappSdkModule],
})
export class MultipleParameterTableComponent
  implements OnInit, OnChanges, OnDestroy
{
  @Input()
  model: ParameterTable = {
    scroll: false,
    parameters: [],
  };

  @Input()
  buffer: ParameterTableBuffer;

  @Input()
  parameterInfo = new Map<string, Parameter>();

  @Input()
  showActions: boolean;

  @Input()
  paused: boolean;

  @Input()
  selection: SelectionModel<string>;

  @Output()
  moveUp = new EventEmitter<number>();

  @Output()
  moveDown = new EventEmitter<number>();

  dataSource = new MatTableDataSource<ParameterTableRecord>([]);

  private syncSubscription: Subscription;

  @ViewChild(YaColumnChooser, { static: true })
  columnChooser: YaColumnChooser;

  columns: YaColumnInfo[] = [
    { id: 'severity', label: 'Severity', visible: true },
    { id: 'name', label: 'Name', alwaysVisible: true },
    { id: 'shortDescription', label: 'Description', visible: true },
    { id: 'longDescription', label: 'Long description', visible: false },
    { id: 'generationTime', label: 'Generation time', visible: true },
    { id: 'receptionTime', label: 'Reception time', visible: false },
    { id: 'rawValue', label: 'Raw', visible: true },
    { id: 'engValue', label: 'Eng', visible: true },
    { id: 'acquisitionStatus', label: 'Acquisition status', visible: true },
  ];

  displayedColumns: string[] = [];

  private showActions$ = new BehaviorSubject<boolean>(false);
  private columnsSubscription: Subscription;

  transformRowForSelection = (item: ParameterTableRecord) => item.name;

  constructor(
    readonly yamcs: YamcsService,
    private changeDetector: ChangeDetectorRef,
    synchronizer: Synchronizer,
  ) {
    this.syncSubscription = synchronizer.syncFast(() => {
      if (!this.paused) {
        this.refreshTable();
      }
    });
  }

  ngOnInit() {
    this.columnsSubscription = combineLatest([
      this.columnChooser.displayedColumns$,
      this.showActions$,
    ]).subscribe(([chosen, showActions]) => {
      this.displayedColumns = showActions
        ? ['select', ...chosen, 'actions']
        : chosen;
    });
    this.refreshTable();
  }

  private refreshTable() {
    const recs: ParameterTableRecord[] = this.model.parameters.map((name) => ({
      name,
    }));
    for (const rec of recs) {
      rec.pval = this.buffer.getLatestValue(rec.name);
    }
    this.dataSource.data = recs;
    this.changeDetector.detectChanges();
  }

  ngOnChanges() {
    this.showActions$.next(!!this.showActions);
  }

  toggleOne(name: string) {
    if (
      !this.selection.isSelected(name) ||
      this.selection.selected.length > 1
    ) {
      this.selection.clear();
    }
    this.selection.toggle(name);
  }

  ngOnDestroy() {
    this.syncSubscription?.unsubscribe();
    this.columnsSubscription?.unsubscribe();
  }
}

export interface ParameterTableRecord {
  name: string;
  pval?: ParameterValue;
}
