// A reproducible set of experiments. Paths are relative to the test workspace.
export function cases(prefix='r59') {
    if (!/^[a-z0-9-]{1,30}$/.test(prefix)) throw Error('Invalid test profile prefix');
    const all=[];
    const add=(id,fixture,script,mode,options=[],audit=null) => {
        const p=prefix+'-'+id;
        let file, world, args;
        if(script==='verify'){
            file=mode+'-'+p; world='rf-verify-'+p; args=[mode,p];
        }else if(script==='benchmark'){
            file='bench-'+mode+'-'+p; world='rf-bench-'+p; args=[mode,p,'5'];
        }else if(script==='launch'){
            file=world='rf-survival-'+p; args=[p];
        }else{
            file=world='rf-'+(script==='players'?'clients':script==='compatibility'?'features':script==='tick-index'?'tickindex':script)+'-'+p;
            args=[p,...(['isolation','furnaces'].includes(script)?[]:[mode])];
        }
        all.push({id,fixture,script,mode,args:[...args,...options],file,world,audit});
    };
    add('live','v2-probe','live','probe',[],'live');
    add('residents','v2-probe','residents','probe');
    add('sim-guard','v2-api','residents','guard');
    add('moving','v2-probe','entities','probe');
    add('moving-guard','v2-api','entities','guard');
    add('moving-disabled','v2-noentity','entities','disabled');
    add('modes','v2-api','modes','guard');
    add('modes-create','v2-machine','modes','create');
    add('blockjobs','v2-api','blockjobs','guard');
    add('blockjobs-create','v2-machine','blockjobs','create');
    add('blockjobs-disabled','v2-noblock','blockjobs','disabled');
    add('packets','packet-on','packets','auto');
    add('packets-base','packet-base','packets','baseline');
    add('packets-guard','packet-guard','packets','guard');
    add('packets-off','packet-off','packets','disabled');
    for(const [id,fixture,mode,n] of [['dispatch-4','v2-main','auto',4],['dispatch-2','v2-main','auto',2],
             ['dispatch-off','v2-main','disabled',4],['dispatch-guard','v2-api','guard',4]])
        add(id,fixture,'crossover',mode,[String(n),'--dispatch'],'crossover');
    // Packing, arrival tickets, random callbacks and autosave each boot twice.
    for(const [id,fixture,mode] of [['','v2-main','auto'],['-off','v2-native','disabled'],['-guard','v2-probe','guard']]){
        for(const script of ['packing','arrivals','tick-index','autosave'])add(script+id,fixture,script,mode);
    }
    add('packing-base','clean','packing','baseline');
    add('packing-uniform','v2-uniform','packing','uniform');
    add('packing-mixed','v2-mixed','packing','mixed');
    add('cpu','v2-main','cpu','auto');
    add('cpu-guard','v2-api','cpu','guard');
    add('palette','v2-main','palette','auto');
    add('palette-off','v2-nocount','palette','disabled');
    add('heightmaps-off','v2-noheights','palette','auto',['--vanilla-heights']);
    add('prepared-off','v2-noprepare','palette','auto',['--no-prepare']);
    add('prepared-direct','v2-directread','palette','auto',['--direct-read']);
    add('palette-guard','v2-api','palette','guard');
    add('palette-base','clean','palette','baseline');
    add('drybox','v2-main','drybox','auto');
    add('drybox-off','v2-nodry','drybox','disabled');
    add('drybox-guard','v2-api','drybox','guard');
    add('drybox-base','clean','drybox','baseline');
    add('borders','v2-main','borders','auto');
    add('borders-off','v2-noborder','borders','disabled');
    add('borders-guard','v2-api','borders','guard');
    add('borders-base','clean','borders','baseline');
    add('sweep','v2-main','sweep','auto');
    add('sweep-off','v2-nosweep','sweep','disabled');
    add('sweep-guard','v2-api','sweep','guard');
    add('sweep-base','clean','sweep','baseline');
    add('watch','v2-main','watch','auto');
    add('watch-off','v2-nodelta','watch','disabled');
    add('watch-guard','v2-api','watch','guard');
    add('watch-base','clean','watch','baseline');
    add('support','v2-main','support','auto');
    add('support-off','v2-nosupport','support','disabled');
    add('support-guard','v2-api','support','guard');
    add('support-base','clean','support','baseline');
    add('fluids','v2-main','fluids','auto');
    add('fluids-off','v2-nofluid','fluids','disabled');
    add('fluids-guard','v2-api','fluids','guard');
    add('fluids-base','clean','fluids','baseline');
    add('walkers','v2-main','walkers','auto');
    add('walkers-off','v2-nowalk','walkers','disabled');
    add('walkers-guard','v2-api','walkers','guard');
    add('walkers-base','clean','walkers','baseline');
    add('spawning','v2-main','spawning','auto');
    add('spawning-off','v2-nospawn','spawning','disabled');
    add('spawning-guard','v2-api','spawning','guard');
    add('caps','v2-main','spawning','auto',['--caps']);
    add('caps-serial','v2-capsserial','spawning','auto',['--caps','--serial']);
    add('tables-off','v2-notables','spawning','auto',['--caps','--no-tables']);
    add('caps-off','v2-nocap','spawning','disabled',['--caps']);
    add('caps-guard','v2-api','spawning','guard',['--caps']);
    add('viewers','v2-main','viewers','auto');
    add('viewers-off','v2-noview','viewers','disabled');
    add('viewers-base','clean','viewers','baseline');
    add('viewers-guard','v2-api','viewers','guard');
    add('steps','v2-probe','steps','probe');
    add('steps-guard','v2-api','steps','guard');
    add('steps-immediate','v2-immediate','steps','probe',['--immediate']);
    add('pages','v2-main','pages','auto');
    add('pages-pressure','v2-main','pages','auto',['--pressure']);
    add('pages-expanded','v2-pagebig','pages','auto',['--pressure','--expanded']);
    add('pages-fifo','v2-pagefifo','pages','auto',['--pressure','--fifo']);
    add('pages-off','v2-nopage','pages','disabled');
    add('pages-base','clean','pages','baseline');
    add('pages-guard','v2-create','pages','guard');
    add('sections','v2-main','sections','auto');
    add('sections-base','clean','sections','baseline');
    add('sections-guard','v2-api','sections','guard');
    add('sections-off','v2-nosections','sections','disabled');
    add('goals','v2-main','goals','auto');
    add('goals-guard','v2-api','goals','guard');
    add('goals-base','clean','goals','baseline');
    add('utility','v2-utility','compatibility','utility');
    add('strict-three','v2-strict','compatibility','utility-strict');
    add('additional','v2-extra','compatibility','utility-extra');
    add('feature-only','v2-scope','compatibility','scoped');
    add('serial','v2-api','live','guard',[],'live');
    add('isolate','v2-probe','isolation','probe',[],'isolation');
    add('cook','v2-probe','furnaces','probe');
    for(const script of ['physics','plants','hoppers','circuits','village']) {
        add(script,'v2-probe',script,'probe');
        add(script+'-guard','v2-api',script,'guard');
    }
    for(const [fixture,mode] of [['v2-main','auto'],['clean','baseline'],['v2-api','api'],
        ['v2-main','safe'],['v2-main','off'],['v2-create','create'],['v2-heavy','create-trusted'],
        ['v2-mods','mods'],['v2-trusted','trusted']]) add(mode,fixture,'verify',mode,['--chunks'],'remote');
    add('command','v2-main','verify','auto',['--command-blocks']);
    add('heavy-live','v2-heavy','live','trusted',['--animals=48'],'live');
    add('launch','v2-launch','launch','auto');
    add('bypass','v2-launch','launch','off',['--forge-only']);
    for (const mode of ['baseline','auto']){
        const dir=mode==='auto'?'v2-main':'clean';
        add('animals-'+mode,dir,'live',mode,['--animals=128','--samples=7'],'live');
        add('mix-'+mode,dir,'players',mode,['--same-world','--mixed','--terrain','--rounds=10','--mobs-per-dimension=64','--samples=5'],'regional');
        add('worlds-'+mode,dir,'players',mode,['--terrain','--rounds=10','--mobs-per-dimension=64','--samples=5'],'clients');
        add('heat-'+mode,dir,'benchmark',mode);
        add('dense-'+mode,dir,'benchmark',mode,['--dense']);
    }
    add('long','v2-main','players','auto',['--same-world','--mixed','--terrain','--rounds=40','--mobs-per-dimension=128','--samples=6'],'regional');
    add('flight','v2-main','live','auto',['--animals=160','--samples=3','--record-cpu'],'live');
    add('topology','v2-probe','topology','probe',[],'topology');
    for(const workers of [2,4])add('only-'+workers,'v2-main','crossover','auto',[String(workers)],'crossover');
    for(const workers of [4,2])add('immediate-'+workers,'v2-main','crossover','auto',[String(workers),'--immediate'],'crossover');
    return all;
}
