import {
  AfterViewInit,
  ChangeDetectorRef,
  Component,
  Input,
  signal,
} from '@angular/core';
import {
  UntypedFormControl,
  UntypedFormGroup,
  Validators,
} from '@angular/forms';
import {
  MessageService,
  TimelineBand,
  WebappSdkModule,
  YamcsService,
  YaSelectOption,
} from '@yamcs/webapp-sdk';
import { BehaviorSubject } from 'rxjs';

@Component({
  selector: 'app-edit-onboard-schedule-band',
  templateUrl: './edit-onboard-schedule-band.component.html',
  imports: [WebappSdkModule],
})
export class EditOnboardScheduleBandComponent implements AfterViewInit {
  @Input()
  form: UntypedFormGroup;

  @Input()
  band: TimelineBand;

  formConfigured$ = new BehaviorSubject<boolean>(false);

  schedulerOptions = signal<YaSelectOption[]>([]);

  constructor(
    private yamcs: YamcsService,
    private messageService: MessageService,
    private changeDetection: ChangeDetectorRef,
  ) {}

  ngAfterViewInit() {
    const current = this.band.properties?.['scheduler'] ?? '';
    const propertiesGroup = this.form.get('properties') as UntypedFormGroup;
    propertiesGroup.addControl(
      'scheduler',
      new UntypedFormControl(current, [Validators.required]),
    );
    this.formConfigured$.next(true);
    this.changeDetection.detectChanges();

    this.yamcs.yamcsClient
      .getOnboardSchedulers(this.yamcs.instance!)
      .then((schedulers) => {
        const names = new Set(schedulers.map((s) => s.name));
        if (current) {
          names.add(current); // may have been removed from the configuration
        }
        this.schedulerOptions.set(
          [...names].map((name) => ({ id: name, label: name })),
        );
      })
      .catch((err) => this.messageService.showError(err));
  }
}
