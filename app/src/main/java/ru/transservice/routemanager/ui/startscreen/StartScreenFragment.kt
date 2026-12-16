package ru.transservice.routemanager.ui.startscreen

import android.app.AlertDialog
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.isVisible
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import androidx.work.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import ru.transservice.routemanager.*
import ru.transservice.routemanager.Config
import ru.transservice.routemanager.R
import ru.transservice.routemanager.animation.AnimateView
import ru.transservice.routemanager.data.local.entities.PhotoOrder
import ru.transservice.routemanager.data.local.entities.SearchType
import ru.transservice.routemanager.data.local.entities.TaskWithData
import ru.transservice.routemanager.databinding.FragmentStartScreenBinding
import ru.transservice.routemanager.extensions.WorkInfoKeys
import ru.transservice.routemanager.extensions.shortFormat
import ru.transservice.routemanager.extensions.tag
import ru.transservice.routemanager.repositories.RootRepository
import ru.transservice.routemanager.service.ErrorAlert
import ru.transservice.routemanager.service.LoadResult
import ru.transservice.routemanager.service.errorDescription
import ru.transservice.routemanager.ui.defects.DefectsFragment
import ru.transservice.routemanager.utils.Probe
import ru.transservice.routemanager.utils.toastLong
import ru.transservice.routemanager.utils.toastShort
import ru.transservice.routemanager.workmanager.UploadFilesWorker
import ru.transservice.routemanager.workmanager.UploadResultWorker
import java.util.UUID

class StartScreenFragment : BaseFragment() {

    private var _binding: FragmentStartScreenBinding? = null
    private val binding get() = _binding!!
    private val vm: StartScreenViewModel by viewModels()
    private var isBtnCloseHidden = true
    private var backPressedTime:Long = 0
    private var progressDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireActivity().installSplashScreen().apply {
            setKeepOnScreenCondition {
                vm.isLoading.value
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,savedInstanceState: Bundle?): View {
        _binding = FragmentStartScreenBinding.inflate(inflater,container,false)
        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        updateRouteInfo()
        binding.closeLayout.visibility = View.GONE
        binding.tvVersion.text = "Версия ${BuildConfig.VERSION_NAME}"
        binding.photoLayout.setOnClickListener { gotoPhotoAlbum() }
        binding.vehicleLayout.setOnClickListener { gotoRouteSettings() }
        binding.routeGroup.setOnClickListener { gotoTaskList() }
        binding.btnLoad.setOnClickListener { syncTask() }
        binding.imageOpenCloseRoute.setOnClickListener { showHideButtonClose() }
        binding.btnFinishRoute.setOnClickListener { finishRoute() }
        binding.msProbe.setOnClickListener { probe() }
        binding.msProbe.visibility = if (Config.isDebug) View.VISIBLE else View.GONE

        vm.getTaskParams().observe(viewLifecycleOwner, { _ -> updateRouteInfo() })

        vm.getUploadingIsNotFinished().observe(viewLifecycleOwner) { result ->
            if (result) {
                showAndObserveUploadProgress()
            }
        }
        setDefectsInputListener()
    }

    override fun handleExit() {
        if (backPressedTime + 2000 > System.currentTimeMillis()) {
            root.moveTaskToBack(true)
            root.finish()
        } else {
            context?.toastLong("Нажмите еще раз для выхода из приложения.")
        }
        backPressedTime = System.currentTimeMillis()
    }

    private fun updateRouteInfo(){
        vm.getTaskParams().value?.let { state ->
            with(binding) {
                routeGroup.visibility = if (state.isLoaded) View.VISIBLE else View.GONE
                if (state.isLoaded) {
                    btnLoad.setImageResource(R.drawable.ic_replay_24)
                }else{
                    btnLoad.setImageResource(R.drawable.ic_add_24)
                }
                atAllCount.text = state.taskCountPoint.toString()
                doneCount.text = state.taskCountPointDone.toString()

                dateOfRoute.text = state.task.routeDate.shortFormat()
                vehicleNumber.text = if (state.task.search_type == SearchType.BY_VEHICLE) state.task.vehicle?.number ?: "" else state.task.route?.name ?: ""
            }
        }
    }
    private fun showHideButtonClose(){
        with(binding.closeLayout){
            val animateView = this.context?.let {
                    context -> AnimateView(this, context, true)
            }
            if (!isBtnCloseHidden) {
                animateView!!.hideHeight()
            }else{
                animateView!!.showHeight()
            }

        }

        with(binding.imageOpenCloseRoute) {
            val animateView = this.context?.let {
                    context -> AnimateView(this, context, true)
            }

            if (!isBtnCloseHidden) {
                animateView!!.rotateBack()
            }else{
                animateView!!.rotate()
            }
        }

        isBtnCloseHidden = !isBtnCloseHidden
    }

    private fun gotoPhotoAlbum() {
        navController.navigate(MainNavigationDirections.actionGlobalPhotoListFragment(null,PhotoOrder.DONT_SET))
    }

    private fun gotoRouteSettings() {
        navController.navigate(StartScreenFragmentDirections.actionStartScreenFragmentToRouteSettingsFragment())
    }

    private fun gotoTaskList() {
        navController.navigate(StartScreenFragmentDirections.actionStartScreenFragmentToTaskListFragment())
    }

    private fun probe() {
        Probe.run(context)
    }

    private fun syncTask() {
        vm.syncTaskData().observe(viewLifecycleOwner, {
            when (it) {
                is LoadResult.Loading -> {
                    (requireActivity() as MainActivity).swipeLayout.isRefreshing = true
                }
                is LoadResult.Success -> {
                    (requireActivity() as MainActivity).swipeLayout.isRefreshing = false

                    context?.toastLong("Добавлено новых строк: ${it.data}")
                }
                is LoadResult.Error -> {
                    (requireActivity() as MainActivity).swipeLayout.isRefreshing = false
                    if (it.e != null) {
                        ErrorAlert.showAlert(
                            "${it.errorDescription()} Отправить отчет об ошибке?",
                            requireContext()
                        )
                    }
                    context?.toastLong("Ошибка загрузки ${it.errorMessage}")
                }
            }
        })
    }

    private fun finishRoute() {
        val alertBuilder = AlertDialog.Builder(context).apply {
            setTitle("Подтвердите действие")
            setMessage("Вы уверены, что хотите завершить маршрут?")
            setPositiveButton("Да, завершить") { _,_ ->
                navController.navigate(StartScreenFragmentDirections.actionStartScreenFragmentToDefectsFragment(DefectsFragment.REQUEST_CODE))
            }
            setNegativeButton("Нет, отменить") { _,_ ->
                showHideButtonClose()
                context?.toastShort("Действие отменено пользователем")
            }
        }
        val alert = alertBuilder.create()
        alert.show()
    }

    private fun setDefectsInputListener() {
        setFragmentResultListener(DefectsFragment.REQUEST_CODE) { _, bundle ->
            bundle.getString(DefectsFragment.DEFECTS_RESULT)?.let {
                vm.finishRoute(it)
                showAndObserveUploadProgress()
            }
        }
    }

    private fun showAndObserveUploadProgress() {
        progressDialog = createProgressDialog()
        progressDialog?.show()
        observeUpload()
    }

    private fun createProgressDialog(): AlertDialog {
        val builder = AlertDialog.Builder(context)
        val inflater = requireActivity().layoutInflater
        builder
            .setView(inflater.inflate(R.layout.dialog_upload_progress,null))
            .setNegativeButton(R.string.cancel) {_,_ ->
                handleCancelUploadWork()
            }
            .setCancelable(false)
        return builder.create()
    }

    private fun observeUpload() {
        vm.getUploadWorkerId().removeObservers(viewLifecycleOwner)
        vm.getUploadWorkerId().observe(viewLifecycleOwner) { requestId ->
            requestId?.let {
                WorkManager.getInstance(AppClass.instance)
                    .getWorkInfoByIdLiveData(requestId)
                    .observe(requireActivity(), Observer { workInfo ->
                        workInfo?.let {
                            updateProgressDialog(it)
                        }
                    })
            }
        }
    }

    private fun updateProgressDialog(info: WorkInfo) {
        progressDialog?.window?.let { dialogWindow ->
            val progressDescription =
                dialogWindow.findViewById<TextView>(R.id.tv_progressDescription)
            val progressBar = dialogWindow.findViewById<ProgressBar>(R.id.progressBar)
            when (info.state) {
                WorkInfo.State.ENQUEUED -> {
                    val countAttempts = info.progress.getInt(WorkInfoKeys.CountAttempts,0)
                    progressBar.isIndeterminate = true
                    progressDescription.text = if (countAttempts == 0) getString(R.string.UploadAwaiting) else "Ожидание выгрузки. Попытка №$countAttempts"
                    setShimmerEffect(dialogWindow, false)
                }
                WorkInfo.State.RUNNING -> {
                    info.progress.getString(WorkInfoKeys.Description)?.let {
                        progressDescription.text = it
                    }
                    setShimmerEffect(dialogWindow, true)
                    val currentProgress = info.progress.getInt(WorkInfoKeys.Progress, 0)
                    Log.d(tag(), "Uploading result current progress $currentProgress ")
                    if (currentProgress != 0) {
                        progressBar.isIndeterminate = false
                        progressBar.progress = info.progress.getInt(WorkInfoKeys.Progress, 0)
                    }else {

                    }
                }
                WorkInfo.State.SUCCEEDED -> {
                    info.progress.getString(WorkInfoKeys.Description)?.let {
                        progressDescription.text = it
                        setShimmerEffect(dialogWindow, false)
                    }
                    progressBar.progress = info.progress.getInt(WorkInfoKeys.Progress, 100)
                    progressDialog?.dismiss()
                    progressDialog = null
                    context?.toastLong("Данные выгружены успешно!")
                                    }
                else -> {
                    progressDialog?.dismiss()
                    progressDialog = null
                    info.outputData.keyValueMap[WorkInfoKeys.Error]?.let {
                        ErrorAlert.showAlert("$it Отправить отчет об ошибке?", requireContext())
                    }
                }
            }
        }
    }

    private fun setShimmerEffect(dialog: Window, turnOn: Boolean){
        val progressDescription =
            dialog.findViewById<TextView>(R.id.tv_progressDescription)
        val progressDescriptionShimmer =
            dialog.findViewById<TextView>(R.id.tv_progressDescription_shimmer)

        progressDescription.isVisible = !turnOn
        progressDescriptionShimmer.isVisible = turnOn
        progressDescriptionShimmer.text = progressDescription.text
    }

    private fun handleCancelUploadWork() {
        val alertBuilder = AlertDialog.Builder(context).apply {
            setTitle("Подтвердите действие")
            setMessage("Вы уверены, что хотите отменить выгрузку? Может произойти потеря данных.")
            setPositiveButton("Да") { _,_ ->
                cancelUploadWork()
                showHideButtonClose()
            }
            setNegativeButton("Нет") { _,_ ->
                vm.checkForIncompleteWork()
            }
        }
        val alert = alertBuilder.create()
        alert.show()
    }

    private fun cancelUploadWork() {
        vm.cancelUploadWorker()
    }

    companion object {
        @JvmStatic
        fun newInstance() = StartScreenFragment()
    }
}

class StartScreenViewModel : ViewModel() {

    private val repository = RootRepository
    private val currentTask = repository.observeTask().asLiveData()

    private val uploadWorkerId: MutableLiveData<UUID?> = MutableLiveData()

    val version get() = AppClass.appVersion

    private val uploadingIsNotFinished = MutableLiveData(false)

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    init {
        checkForIncompleteWork()
    }

    fun getUploadingIsNotFinished() = uploadingIsNotFinished

    fun getUploadWorkerId() = uploadWorkerId

    fun syncTaskData(): MutableLiveData<LoadResult<Int>>{
        val result: MutableLiveData<LoadResult<Int>> =
            MutableLiveData(LoadResult.Loading())
        viewModelScope.launch {
            repository.syncData(repository.getTaskValue()) { loadResult ->
                result.postValue(loadResult)
            }
        }
        return result
    }

    fun finishRoute(defectsInfo: String) = viewModelScope.launch {
        repository.updateTask(
            currentTask.value!!.task.copy(defects = defectsInfo)
        )
        startUploadWorker()
    }

    fun startUploadWorker(){
        // cancel all previous work for uploading files
        WorkManager.getInstance(AppClass.instance).cancelAllWorkByTag(UploadFilesWorker.workerTag)
        val request = UploadResultWorker.requestOneTimeWorkExpedited()
        uploadWorkerId.value = request.id
        WorkManager.getInstance(AppClass.instance)
            .enqueueUniqueWork(
                UploadResultWorker.workerTag,
                ExistingWorkPolicy.KEEP,
                request)
    }

    fun cancelUploadWorker() {
        WorkManager.getInstance(AppClass.instance).cancelAllWorkByTag(UploadResultWorker.workerTag)
        uploadWorkerId.value = null
        checkForIncompleteWork()
    }

    //Check if there is any incomplete work
    fun checkForIncompleteWork()  {
        viewModelScope.launch {
            val workInfo =
                WorkManager.getInstance(AppClass.instance)
                    .getWorkInfosByTag(UploadResultWorker.workerTag)
                    .get()

            workInfo?.let {
                uploadingIsNotFinished.postValue(
                    workInfo.any {
                        !it.state.isFinished
                    }
                )
                uploadWorkerId.value = workInfo.lastOrNull { !it.state.isFinished }?.id
            }
            _isLoading.value = false
        }
    }

    fun getTaskParams(): LiveData<TaskWithData> {
        return currentTask
    }
}